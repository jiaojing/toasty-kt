package toasty.jdbc

import java.sql.ResultSet
import java.sql.SQLException
import java.sql.SQLTimeoutException
import javax.sql.DataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import toasty.core.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import java.sql.Connection as JdbcSession

/** Borrows independent auto-commit connections. The application retains ownership of the DataSource. */
abstract class JdbcConnector protected constructor(
    private val dataSource: DataSource,
    private val dialect: JdbcDialect,
    queryTimeout: Duration? = null,
) : Connector {
    private val queryTimeoutSeconds = queryTimeout?.jdbcSeconds()
    override val capabilities: Capabilities get() = dialect.capabilities
    override fun preview(schema: DbSchema, operation: Operation): SqlPreview = previewSql(schema, operation, dialect)
    override suspend fun connect(): Connection = open()

    /** Explicit DDL for setup/tests, not automatic schema migration. */
    suspend fun createSchema(schema: DbSchema) {
        val statements = schema.tables.map { table ->
            val definitions = table.columns.map(dialect::column).toMutableList()
            fun key(kind: String, columns: List<ColumnId>) = kind + columns.joinToString(", ", " (", ")") { dialect.quote(it.name) }
            if (table.primaryKey.size > 1) definitions += key("PRIMARY KEY", table.primaryKey)
            table.uniqueKeys.filter { it.size > 1 }.forEach { definitions += key("UNIQUE", it) }
            definitions.joinToString(", ", "CREATE TABLE ${dialect.quote(table.id.name)} (", ")")
        }
        val connection = open()
        var failure: Throwable? = null
        try { connection.createSchema(statements) }
        catch (cause: Throwable) { failure = cause; throw cause }
        finally {
            try { connection.close() }
            catch (cleanup: Throwable) {
                if (failure == null) throw cleanup
                if (cleanup !== failure) failure.addSuppressed(cleanup)
            }
        }
    }

    private suspend fun open(): JdbcConnection {
        var acquired: JdbcSession? = null
        try {
            return withContext(Dispatchers.IO) {
                val jdbc = dataSource.connection
                acquired = jdbc
                if (!jdbc.autoCommit) throw InvalidTransaction("DataSource must provide independent auto-commit connections")
                JdbcConnection(jdbc, dialect, queryTimeoutSeconds)
            }
        } catch (failure: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) {
                try { acquired?.close() }
                catch (cleanup: Throwable) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
            }
            if (failure is SQLException) throw dialect.classify(failure)
            throw failure
        }
    }
}

private class JdbcConnection(
    private val jdbc: JdbcSession,
    private val dialect: JdbcDialect,
    private val queryTimeoutSeconds: Int?,
) : Connection {
    private val gate = Mutex()
    private var closed = false
    private var inTransaction = false
    private var rollbackOnly = false

    override suspend fun execute(schema: DbSchema, operation: Operation): ExecResponse = gate.withLock {
        checkOpen()
        if (rollbackOnly && operation != Operation.Transaction(TransactionAction.ROLLBACK)) {
            throw InvalidTransaction("Database transaction has failed and must roll back")
        }
        dialect.capabilities.requireSupported(operation)
        if (operation is Operation.QuerySql) schema.validate(operation.statement)
        withContext(Dispatchers.IO) {
            try {
                when (operation) {
                    is Operation.QuerySql -> executeSql(previewSql(schema, operation, dialect), exactWidth = true)
                    is Operation.RawSql -> executeSql(previewSql(schema, operation, dialect), exactWidth = false)
                    is Operation.Transaction -> transaction(operation.action)
                    is Operation.BatchWrite -> executeBatch(schema, operation)
                }
            } catch (failure: SQLException) {
                if (inTransaction && dialect.transactionErrorsAbort) rollbackOnly = true
                throw statementFailure(failure)
            }
        }
    }

    suspend fun createSchema(statements: List<String>) = gate.withLock {
        checkOpen()
        withContext(Dispatchers.IO) {
            try {
                transaction(TransactionAction.BEGIN)
                statements.forEach { text -> jdbc.createStatement().use {
                    queryTimeoutSeconds?.let { seconds -> it.queryTimeout = seconds }
                    it.executeUpdate(text)
                } }
                transaction(TransactionAction.COMMIT)
            } catch (failure: SQLException) { throw statementFailure(failure) }
        }
    }

    private fun executeSql(sql: SqlPreview, exactWidth: Boolean): ExecResponse = jdbc.prepareStatement(sql.text).use { statement ->
        queryTimeoutSeconds?.let { statement.queryTimeout = it }
        dialect.bind(statement, sql.parameterSets.single())
        if (statement.execute()) {
            statement.resultSet.use { rows ->
                if (sql.resultColumns.isEmpty()) throw InvalidResult("Unexpected result rows")
                val columns = sql.resultColumns
                val metadata = rows.metaData
                val positions = if (exactWidth || columns.first().name == null) {
                    if (metadata.columnCount != columns.size) throw InvalidResult("Unexpected result width")
                    columns.indices.map { it + 1 }
                } else {
                    val labels = (1..metadata.columnCount).groupBy { metadata.getColumnLabel(it) }
                    columns.map { column ->
                        val matching = labels[column.name] ?: throw InvalidResult("Missing result column ${column.name}")
                        if (matching.size != 1) throw InvalidResult("Ambiguous result column ${column.name}")
                        matching.single()
                    }
                }
                readRows(rows, RowShape(columns.map { it.type }), positions)
            }
        } else {
            if (sql.resultColumns.isNotEmpty()) throw InvalidResult("Expected result rows")
            ExecResponse.Affected(statement.largeUpdateCount)
        }
    }

    private fun executeBatch(schema: DbSchema, operation: Operation.BatchWrite): ExecResponse {
        if (!inTransaction) throw InvalidTransaction("Write batches require an active transaction")
        val sql = previewSql(schema, operation, dialect)
        return jdbc.prepareStatement(sql.text).use { statement ->
            queryTimeoutSeconds?.let { statement.queryTimeout = it }
            sql.parameterSets.forEach { parameters ->
                statement.clearParameters()
                dialect.bind(statement, parameters)
                statement.addBatch()
            }
            ExecResponse.Batch(readBatchCounts(statement.executeLargeBatch(), sql.parameterSets.size))
        }
    }

    private fun readRows(rows: ResultSet, shape: RowShape, positions: List<Int>): ExecResponse.Rows {
        val values = buildList {
            while (rows.next()) add(shape.columns.mapIndexed { index, type -> dialect.read(rows, positions[index], type) })
        }
        return ExecResponse.Rows(shape, values)
    }

    private fun transaction(action: TransactionAction): ExecResponse {
        when (action) {
            TransactionAction.BEGIN -> {
                if (inTransaction) throw InvalidTransaction("Connection already has an active transaction")
                jdbc.autoCommit = false
                inTransaction = true
                rollbackOnly = false
            }
            TransactionAction.COMMIT -> {
                if (!inTransaction) throw InvalidTransaction("No transaction to commit")
                jdbc.commit()
                inTransaction = false
                jdbc.autoCommit = true
            }
            TransactionAction.ROLLBACK -> {
                if (!inTransaction) throw InvalidTransaction("No transaction to roll back")
                jdbc.rollback()
                inTransaction = false
                rollbackOnly = false
                jdbc.autoCommit = true
            }
        }
        return ExecResponse.Completed
    }

    override suspend fun close() = withContext(NonCancellable) {
        gate.withLock {
            if (!closed) {
                closed = true
                withContext(Dispatchers.IO) {
                    var failure: Throwable? = null
                    fun failed(cause: Throwable) {
                        val error = if (cause is SQLException) dialect.classify(cause) else cause
                        if (failure == null) failure = error else if (failure !== error) failure.addSuppressed(error)
                    }
                    try {
                        if (inTransaction) jdbc.rollback()
                        if (!jdbc.autoCommit) jdbc.autoCommit = true
                    } catch (cause: Throwable) {
                        failed(cause)
                        // Never switch a connection with an uncertain transaction to auto-commit: that could commit it.
                        try { jdbc.abort { it.run() } } catch (abort: Throwable) { failed(abort) }
                    } finally {
                        try { jdbc.close() } catch (cause: Throwable) { failed(cause) }
                    }
                    failure?.let { throw it }
                }
            }
        }
    }

    private fun checkOpen() { if (closed) throw ConnectionClosed() }

    private fun statementFailure(cause: SQLException): ToastyException =
        if (cause is SQLTimeoutException) StatementCancelled(cause) else dialect.classify(cause)
}

private fun Duration.jdbcSeconds(): Int {
    require(isFinite() && this >= Duration.ZERO && this <= Int.MAX_VALUE.seconds) {
        "queryTimeout must be finite and between zero and ${Int.MAX_VALUE} seconds"
    }
    val whole = inWholeSeconds
    return (whole + if (this > whole.seconds) 1 else 0).toInt()
}
