package toasty.runtime

import toasty.core.isGrouped
import toasty.core.Capabilities
import toasty.core.ColumnId
import toasty.core.ConflictAction
import toasty.core.DbSchema
import toasty.core.Expr
import toasty.core.InvalidStatement
import toasty.core.Operation
import toasty.core.RawSql
import toasty.core.Statement
import toasty.core.UnsupportedFeature
import toasty.core.Value
import toasty.core.validate
import toasty.core.WriteBatch

data class ExecutionPlan(val operation: Operation.QuerySql)

class Planner(private val schema: DbSchema, private val capabilities: Capabilities) {
    fun plan(batch: WriteBatch): Operation.BatchWrite {
        val operation = Operation.BatchWrite(batch)
        capabilities.requireSupported(operation)
        batch.statements.forEach {
            when (it) {
                is Operation.QuerySql -> plan(it.statement)
                is Operation.RawSql -> plan(it.statement)
                else -> throw InvalidStatement("Invalid write batch operation")
            }
        }
        return operation
    }

    fun plan(operation: Operation): Operation = when (operation) {
        is Operation.QuerySql -> plan(operation.statement).operation
        is Operation.RawSql -> plan(operation.statement)
        is Operation.BatchWrite -> plan(operation.batch)
        is Operation.Transaction -> throw InvalidStatement("Transaction control has no SQL preview")
    }

    fun plan(statement: RawSql): Operation.RawSql {
        val operation = Operation.RawSql(statement)
        capabilities.requireSupported(operation)
        if (capabilities.maxBindParameters?.let { statement.parameters.size > it } == true) {
            throw UnsupportedFeature("raw SQL binding parameter budget")
        }
        return operation
    }

    fun plan(statement: Statement): ExecutionPlan {
        schema.validate(statement)
        val operation = Operation.QuerySql(statement)
        capabilities.requireSupported(operation)
        if (capabilities.maxBindParameters?.let { statement.bindCount() > it } == true) {
            throw UnsupportedFeature("statement binding parameter budget")
        }
        return ExecutionPlan(operation)
    }

    internal fun plan(batch: BatchReadPlan): BatchExecutionPlan {
        val parent = plan(batch.parent).operation
        plan(batch.children)
        fun key(statement: Statement.Select, column: ColumnId) = schema.table(statement.table).column(column).also {
            if (statement.projection.none { it.expression == Expr.Column(column) }) throw InvalidStatement("Batch key must be selected")
        }
        if (batch.parent.isGrouped() || batch.children.isGrouped()) throw InvalidStatement("Dependent reads cannot use grouped queries")
        val input = key(batch.parent, batch.parentKey)
        val target = key(batch.children, batch.foreignKey)
        if (input.type.scalar != target.type.scalar) throw InvalidStatement("Batch key types do not match")
        if (batch.children.limit != null) throw InvalidStatement("Batch child query cannot have a global LIMIT")
        if (batch.children.offset != null) throw InvalidStatement("Batch child query cannot have a global OFFSET")
        capabilities.requireSupported(Operation.Transaction(toasty.core.TransactionAction.BEGIN))
        val budget = capabilities.maxBindParameters?.minus(batch.children.bindCount()) ?: Int.MAX_VALUE
        if (budget <= 0) throw UnsupportedFeature("batch keys exceed the remaining binding parameter budget")
        return BatchExecutionPlan(batch, parent, budget)
    }
}

private fun Expr.bindCount(): Int = when (this) {
    is Expr.Aggregate -> operand?.bindCount() ?: 0
    is Expr.Arithmetic -> left.bindCount() + right.bindCount()
    is Expr.Column, is Expr.Incoming -> 0
    is Expr.Literal -> if (value == Value.Null) 0 else 1
    is Expr.Eq -> left.bindCount() + right.bindCount()
    is Expr.Compare -> left.bindCount() + right.bindCount()
    is Expr.And -> predicates.sumOf { it.bindCount() }
    is Expr.Or -> predicates.sumOf { it.bindCount() }
    is Expr.Not -> operand.bindCount()
    is Expr.IsNull -> operand.bindCount()
    is Expr.In -> if (values.isEmpty()) 0 else operand.bindCount() + values.count { it != Value.Null }
    is Expr.Like -> operand.bindCount() + 2
}

private fun Statement.bindCount(): Int = when (this) {
    is Statement.Select -> projection.sumOf { it.expression.bindCount() } + (where?.bindCount() ?: 0) +
        groupBy.sumOf { it.bindCount() } + (having?.bindCount() ?: 0) +
        (if (distinct) 0 else orderBy.sumOf { it.expression.bindCount() }) +
        (if (limit == null) 0 else 1) + (if (offset == null) 0 else 1)
    is Statement.Insert -> values.bindCount() + ((conflict?.action as? ConflictAction.Update)?.values?.bindCount() ?: 0)
    is Statement.Update -> values.sumOf { if (it.expression is Expr.Literal) 1 else it.expression.bindCount() } + (where?.bindCount() ?: 0)
    is Statement.Delete -> where?.bindCount() ?: 0
}

private fun List<toasty.core.Assignment>.bindCount(): Int =
    sumOf { if (it.expression is Expr.Literal) 1 else it.expression.bindCount() }
