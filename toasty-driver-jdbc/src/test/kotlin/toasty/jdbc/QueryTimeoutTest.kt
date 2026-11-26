package toasty.jdbc

import java.lang.reflect.Proxy
import java.sql.ParameterMetaData
import java.sql.PreparedStatement
import java.sql.SQLException
import java.sql.SQLTimeoutException
import javax.sql.DataSource
import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.core.*
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

private inline fun <reified T> proxy(noinline call: (String, Array<out Any?>?) -> Any?): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args -> call(method.name, args) } as T

private class TimeoutSource {
    var opened = 0
    var closed = 0
    var statementsClosed = 0
    var failure: SQLException? = null
    val applied = mutableListOf<Int>()
    private val metadata = proxy<ParameterMetaData> { name, _ ->
        if (name == "getParameterCount") 0 else error(name)
    }
    private fun statement(): PreparedStatement {
        var timeout = 7 // An application/driver default which null configuration must preserve.
        return proxy { name, args -> when (name) {
            "setQueryTimeout" -> { timeout = args!![0] as Int; null }
            "getParameterMetaData" -> metadata
            "clearParameters", "addBatch" -> null
            "execute", "executeUpdate", "executeLargeBatch" -> {
                applied += timeout
                failure?.let { throw it }
                when (name) { "execute" -> false; "executeUpdate" -> 0; else -> longArrayOf(1) }
            }
            "getLargeUpdateCount" -> 1L
            "close" -> { statementsClosed++; null }
            else -> error(name)
        } }
    }
    val source = proxy<DataSource> { name, _ ->
        if (name != "getConnection") error(name)
        opened++
        var auto = true
        proxy<java.sql.Connection> { method, args -> when (method) {
            "getAutoCommit" -> auto
            "setAutoCommit" -> { auto = args!![0] as Boolean; null }
            "createStatement", "prepareStatement" -> statement()
            "commit", "rollback" -> null
            "close" -> { closed++; null }
            else -> error(method)
        } }
    }
}

private class TimeoutDialect : JdbcDialect {
    override val capabilities = Capabilities(sql = true, transactions = true, batchWrites = true)
    override fun typeName(scalar: ScalarType) = "BIGINT"
    override fun column(column: ColumnDef) = "id BIGINT"
    override fun validateSql(text: String, batch: Boolean) = Unit
    override fun classify(cause: SQLException): ToastyException = BackendFailure(cause)
}

private class TimeoutConnector(source: DataSource, timeout: Duration?) : JdbcConnector(source, TimeoutDialect(), timeout)

class QueryTimeoutTest {
    private val table = TableId("items")
    private val schema = DbSchema(listOf(TableDef(table, listOf(
        ColumnDef(ColumnId(table, "id"), ValueType(ScalarType.LONG), primaryKey = true, autoIncrement = true),
    ))))
    private val insert = Operation.QuerySql(Statement.Insert(table, emptyList()))

    @Test
    fun `timeout preserves driver defaults or rounds up on ordinary batch and DDL statements`() = runBlocking {
        for ((timeout, seconds) in listOf(null to 7, Duration.ZERO to 0, 1.nanoseconds to 1, 1200.milliseconds to 2)) {
            val recording = TimeoutSource()
            val connector = TimeoutConnector(recording.source, timeout)
            connector.createSchema(schema)
            val connection = connector.connect()
            try {
                connection.execute(schema, insert)
                connection.execute(schema, Operation.Transaction(TransactionAction.BEGIN))
                connection.execute(schema, Operation.BatchWrite(WriteBatch(listOf(insert))))
                connection.execute(schema, Operation.Transaction(TransactionAction.COMMIT))
            } finally { connection.close() }
            assertEquals(listOf(seconds, seconds, seconds), recording.applied)
            assertEquals(3, recording.statementsClosed)
            assertEquals(recording.opened, recording.closed)
        }
    }

    @Test
    fun `invalid timeout configuration is rejected before acquiring any connections`() {
        val recording = TimeoutSource()
        for (timeout in listOf((-1).nanoseconds, Duration.INFINITE, Int.MAX_VALUE.seconds + 1.nanoseconds)) {
            assertFailsWith<IllegalArgumentException> { TimeoutConnector(recording.source, timeout) }
        }
        TimeoutConnector(recording.source, Int.MAX_VALUE.seconds)
        assertEquals(0, recording.opened)
    }

    @Test
    fun `JDBC timeout retains its cause and closes statement and connection`() = runBlocking {
        val recording = TimeoutSource().apply { failure = SQLTimeoutException("driver timeout") }
        val connection = TimeoutConnector(recording.source, 1.seconds).connect()
        try {
            val failure = assertFailsWith<StatementCancelled> { connection.execute(schema, insert) }
            assertTrue(generateSequence<Throwable>(failure) { it.cause }.any { it === recording.failure })
        } finally { connection.close() }
        assertEquals(1, recording.statementsClosed)
        assertEquals(1, recording.closed)
    }
}
