package toasty.sql

import toasty.core.ExecResponse
import toasty.core.InvalidResult
import toasty.core.Operation
import toasty.core.RawSql
import toasty.core.ResultColumn
import toasty.core.SqlPreview
import toasty.core.TypedValue
import toasty.model.BooleanCodec
import toasty.model.Columns
import toasty.model.Command
import toasty.model.LongCodec
import toasty.model.Mapping
import toasty.model.Projection
import toasty.model.Query
import toasty.model.QueryReader
import toasty.model.QueryRows
import toasty.model.Row
import toasty.model.StringCodec
import toasty.model.Table
import toasty.model.ValueCodec
import toasty.runtime.Executor

/** Native SQL with immutable typed bindings. No identifiers, lists, or SQL fragments are substituted. */
class Sql internal constructor(
    private val text: String,
    private val parameters: List<TypedValue>
) : Command<Long>() {
    override fun operation(executor: Executor): Operation.RawSql =
        Operation.RawSql(RawSql(text, parameters))

    fun <T> bind(value: T, codec: ValueCodec<T>): Sql =
        Sql(text, parameters + TypedValue(codec.type, codec.encode(value)))

    fun bind(value: Long): Sql = bind(value, LongCodec)
    fun bind(value: String): Sql = bind(value, StringCodec)
    fun bind(value: Boolean): Sql = bind(value, BooleanCodec)
    fun bind(value: Int): Sql = bind(value, toasty.model.IntCodec)
    fun bind(value: Double): Sql = bind(value, toasty.model.DoubleCodec)
    fun bind(value: ByteArray): Sql = bind(value, toasty.model.BytesCodec)

    fun <R> rows(mapping: Mapping<R>): Query<R> =
        Query(RawSqlQueryReader(RawSql(text, parameters, mapping.columns), mapping))

    fun <R : Any> rows(table: Table<R>): Query<R> = rows(table.defaultMapping())

    fun <S : Any> rows(columns: Columns<S>): Query<Row<S>> = rows(columns.rowMapping())

    fun <R> rows(mapper: Projection<*, R>): Query<R> = rows(mapper.mapping)

    /** A scalar query must return exactly one column; its SQL label is unrestricted. */
    fun <R> rows(codec: ValueCodec<R>): Query<R> =
        rows(Mapping(listOf(ResultColumn(null, codec.type))) { values -> codec.decode(values.single()) })

    override suspend fun run(executor: Executor): Long =
        (executor.execute(RawSql(text, parameters)) as? ExecResponse.Affected)?.count
            ?: throw InvalidResult("SQL command must return an affected-row count")
}

fun sql(text: String): Sql = Sql(text, emptyList())

private class RawSqlQueryReader<R>(
    private val statement: RawSql,
    private val mapping: Mapping<R>,
) : QueryReader<R> {
    private val expectedTypes = mapping.columns.map { it.type }

    // Cardinality is checked on the result of the original SQL statement.
    override fun preview(executor: Executor, maxRows: Int?): SqlPreview =
        executor.preview(Operation.RawSql(statement))

    override suspend fun readRows(executor: Executor, maxRows: Int?): QueryRows<R> {
        val response = executor.execute(statement) as? ExecResponse.Rows
            ?: throw InvalidResult("Expected SQL result rows")
        if (response.shape.columns != expectedTypes) {
            throw InvalidResult("SQL result shape does not match mapping")
        }

        val rows = response.rows
        return QueryRows(rows.size) { index -> mapping.decode(rows[index]) }
    }
}
