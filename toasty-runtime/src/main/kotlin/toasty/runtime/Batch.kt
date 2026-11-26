package toasty.runtime

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import toasty.core.resultColumns
import toasty.core.ColumnId
import toasty.core.Connection
import toasty.core.DbSchema
import toasty.core.ExecResponse
import toasty.core.Expr
import toasty.core.InvalidResult
import toasty.core.Operation
import toasty.core.RowShape
import toasty.core.Statement
import toasty.core.Value

/** A storage-only dependency: selected parent keys feed a batched child SELECT. */
data class BatchReadPlan(
    val parent: Statement.Select,
    val parentKey: ColumnId,
    val children: Statement.Select,
    val foreignKey: ColumnId,
)

class BatchReadResponse(
    val parents: ExecResponse.Rows,
    val childShape: RowShape,
    childrenByKey: Map<Value, List<List<Value>>>,
) {
    val childrenByKey = childrenByKey.mapValues { (_, rows) ->
        rows.map { it.toList().also(childShape::validate) }
    }
}

internal class BatchExecutionPlan(
    private val batch: BatchReadPlan,
    private val parent: Operation.QuerySql,
    private val budget: Int,
) {
    suspend fun execute(schema: DbSchema, connection: Connection): BatchReadResponse {
        suspend fun read(statement: Statement.Select, operation: Operation.QuerySql): ExecResponse.Rows {
            currentCoroutineContext().ensureActive()
            val response = connection.execute(schema, operation) as? ExecResponse.Rows
                ?: throw InvalidResult("Batch query must return rows")
            val expected = schema.resultColumns(statement).map { it.type }
            if (response.shape.columns != expected) throw InvalidResult("Batch result shape does not match its projection")
            return response
        }
        val parents = read(batch.parent, parent)
        val inputIndex = batch.parent.projection.indexOfFirst { it.expression == Expr.Column(batch.parentKey) }
        val childIndex = batch.children.projection.indexOfFirst { it.expression == Expr.Column(batch.foreignKey) }
        val keys = parents.rows.map { it[inputIndex] }.filterNot { it == Value.Null }.distinct()
        val grouped = linkedMapOf<Value, MutableList<List<Value>>>()
        for (chunk in keys.chunked(budget)) {
            val matching = Expr.In(Expr.Column(batch.foreignKey), chunk)
            val filter = batch.children.where?.let { Expr.And(listOf(it, matching)) } ?: matching
            val statement = batch.children.copy(where = filter)
            read(statement, Operation.QuerySql(statement)).rows.forEach { row ->
                grouped.getOrPut(row[childIndex]) { mutableListOf() }.add(row)
            }
        }
        val childShape = RowShape(schema.resultColumns(batch.children).map { it.type })
        return BatchReadResponse(parents, childShape, grouped)
    }
}
