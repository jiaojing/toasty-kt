package toasty.model

import toasty.Database
import toasty.core.ExecResponse
import toasty.core.InvalidResult
import toasty.core.InvalidSchema
import toasty.core.InvalidStatement
import toasty.core.Statement
import toasty.core.TableDef
import toasty.core.resultColumns
import toasty.core.returningColumns
import toasty.core.Operation
import toasty.core.SqlPreview
import toasty.core.UnsupportedFeature
import toasty.runtime.Executor

internal class QuerySource(val root: Any, val table: TableDef) {
    fun validate(executor: Executor) {
        val registered = executor.schema.table(table.id)
        if (registered.columns != table.columns || registered.primaryKey != table.primaryKey || registered.uniqueKeys != table.uniqueKeys) {
            throw InvalidSchema("Query definition does not match the registered database schema")
        }
    }
}

/** Cardinality is checked before decoding any buffered domain value. */
internal class QueryRows<R>(val size: Int, private val decode: (Int) -> R) {
    fun value(index: Int): R = decode(index)
}

/** SQL preview and buffered reads, with a row limit hint for cardinality checks. */
internal interface QueryReader<R> {
    fun preview(executor: Executor, maxRows: Int?): SqlPreview
    suspend fun readRows(executor: Executor, maxRows: Int?): QueryRows<R>
}

/** An immutable description, without a database, transaction, cached rows, or iterator. */
open class Query<R> internal constructor(
    private val reader: QueryReader<R>
) : Command<List<R>>() {
    override fun preview(executor: Executor): SqlPreview =
        reader.preview(executor, maxRows = null)

    override suspend fun run(executor: Executor): List<R> {
        val rows = reader.readRows(executor, maxRows = null)
        return List(rows.size, rows::value)
    }

    /** Declares exactly-one cardinality; constructing this command does not execute or truncate the query. */
    fun one(): Command<R> = One(reader)

    /** Declares zero-or-one cardinality. SQL NULL and an absent row can both produce null. */
    fun oneOrNull(): Command<R?> = OneOrNull(reader)
}

private const val SINGLE_ROW_CHECK_LIMIT = 2

private class One<R>(private val reader: QueryReader<R>) : Command<R>() {
    override fun preview(executor: Executor): SqlPreview =
        reader.preview(executor, SINGLE_ROW_CHECK_LIMIT)

    override suspend fun run(executor: Executor): R {
        val rows = reader.singleRows(executor)
        if (rows.size == 0) throw RecordNotFound()
        return rows.value(0)
    }
}

private class OneOrNull<R>(private val reader: QueryReader<R>) : Command<R?>() {
    override fun preview(executor: Executor): SqlPreview =
        reader.preview(executor, SINGLE_ROW_CHECK_LIMIT)

    override suspend fun run(executor: Executor): R? {
        val rows = reader.singleRows(executor)
        return if (rows.size == 0) null else rows.value(0)
    }
}

private suspend fun <R> QueryReader<R>.singleRows(executor: Executor): QueryRows<R> {
    val rows = readRows(executor, SINGLE_ROW_CHECK_LIMIT)
    if (rows.size > 1) throw UnexpectedRecordCount()
    return rows
}

abstract class Command<R> internal constructor() {
    internal abstract suspend fun run(executor: Executor): R
    internal open fun operation(executor: Executor): Operation =
        throw UnsupportedFeature("only ordinary writes may enter a write batch")

    internal open fun preview(executor: Executor): SqlPreview =
        executor.preview(operation(executor))
}

class RecordNotFound : RuntimeException("Expected one record; found none")
class UnexpectedRecordCount : RuntimeException("Expected at most one record; found multiple")

suspend fun <R> Command<R>.runOn(database: Database): R = database.run(this)

internal fun <S : Any, R> resultQuery(
    source: QuerySource,
    statement: Statement,
    selected: Projection<S, R>
): Query<R> = Query(resultReader(source, statement, selected))

internal fun <S : Any, R> resultReader(
    source: QuerySource,
    statement: Statement,
    selected: Projection<S, R>,
): QueryReader<R> {
    selected.requireRoot(source.root)
    val matches = if (statement is Statement.Select) statement.projection == selected.selectItems()
    else statement.returningColumns() == selected.storageColumns()
    if (statement.table != source.table.id || !matches) {
        throw InvalidStatement("Result projection does not match its statement")
    }
    return StatementQueryReader(source, statement, selected.mapping)
}

private class StatementQueryReader<R>(
    private val source: QuerySource,
    private val statement: Statement,
    private val mapping: Mapping<R>,
) : QueryReader<R> {
    override fun preview(executor: Executor, maxRows: Int?): SqlPreview =
        executor.preview(Operation.QuerySql(statementFor(executor, maxRows)))

    override suspend fun readRows(executor: Executor, maxRows: Int?): QueryRows<R> {
        val actual = statementFor(executor, maxRows)
        val response = executor.execute(actual) as? ExecResponse.Rows
            ?: throw InvalidResult("Expected result rows")
        val expected = executor.schema.resultColumns(actual).map { it.type }
        if (response.shape.columns != expected) throw InvalidResult("Result shape does not match the selected columns")
        return QueryRows(response.rows.size) { index -> mapping.decode(response.rows[index]) }
    }

    private fun statementFor(executor: Executor, maxRows: Int?): Statement {
        source.validate(executor)
        return if (statement is Statement.Select) statement.withMaxRows(maxRows) else statement
    }
}

internal fun Statement.Select.withMaxRows(maxRows: Int?): Statement.Select {
    if (maxRows == null) return this
    return copy(limit = limit?.coerceAtMost(maxRows) ?: maxRows)
}
