package toasty.model

import toasty.core.ColumnId
import toasty.core.ExecResponse
import toasty.core.InvalidResult
import toasty.core.InvalidStatement
import toasty.core.Operation
import toasty.core.Statement
import toasty.runtime.Executor

/** A write with a fixed target and assignments. Execution returns its affected-row count by default. */
open class TableMutation<S : Any> internal constructor(
    private val source: QuerySource,
    private val statement: Statement,
    private val complete: Projection<S, S>,
) : Command<Long>() {
    init {
        if (statement is Statement.Select) throw InvalidStatement("A table mutation requires a write statement")
    }

    final override fun operation(executor: Executor): Operation.QuerySql {
        source.validate(executor)
        return Operation.QuerySql(statement)
    }

    final override suspend fun run(executor: Executor): Long =
        (executor.execute(operation(executor).statement) as? ExecResponse.Affected)?.count
            ?: throw InvalidResult("Mutation must return an affected-row count")

    /** Returns rows from this write without changing its target, repeating it, or limiting it. */
    fun returning(): Query<S> = returning(complete)

    fun <T> returning(column: Path<S, T>): Query<T> = returning(projection = column)

    fun returning(vararg columns: Path<S, *>): Query<Row<S>> =
        returning(rowProjection(columns.toList(), source.root))

    fun <R> returning(projection: Projection<S, R>): Query<R> =
        resultQuery(source, returningStatement(projection.storageColumns()), projection)

    private fun returningStatement(columns: List<ColumnId>): Statement = when (statement) {
        is Statement.Insert -> statement.copy(returning = columns)
        is Statement.Update -> statement.copy(returning = columns)
        is Statement.Delete -> statement.copy(returning = columns)
        is Statement.Select -> throw InvalidStatement("A table mutation requires a write statement")
    }
}
