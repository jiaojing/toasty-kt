package toasty.core

/** Shared storage-level rules, used before I/O by the planner and defensively by adapters. */
fun DbSchema.validate(statement: Statement) {
    val table = table(statement.table)
    fun scope(expr: Expr?, incoming: Boolean = false) {
        if (expr == null) return
        if (expr is Expr.Incoming && !incoming) throw InvalidStatement("Incoming values require a conflict update assignment")
        expr.operands().forEach { scope(it, incoming) }
    }
    fun noAggregate(expr: Expr?, clause: String) {
        if (expr?.hasAggregate() == true) throw InvalidStatement("$clause cannot contain aggregates")
    }
    fun predicate(expr: Expr?, clause: String) {
        scope(expr)
        if (expr != null && table.expressionType(expr)?.scalar != ScalarType.BOOLEAN) {
            throw InvalidStatement("$clause requires a boolean predicate")
        }
    }
    fun assignments(values: List<Assignment>, insert: Boolean = false, incoming: Boolean = false) {
        if (values.map { it.column }.distinct().size != values.size) throw InvalidStatement("Duplicate assignment")
        fun noColumn(expr: Expr) {
            if (expr is Expr.Column) throw InvalidStatement("INSERT VALUES cannot reference table columns")
            expr.operands().forEach(::noColumn)
        }
        values.forEach {
            scope(it.expression, incoming)
            noAggregate(it.expression, "Assignment")
            if (insert) noColumn(it.expression)
            val target = table.column(it.column).type
            val source = table.expressionType(it.expression)
            if (source == null && !target.nullable || source != null &&
                (target.scalar != source.scalar || !target.nullable && source.nullable)) {
                throw InvalidStatement("Assignment type mismatch")
            }
        }
    }
    statement.returningColumns().forEach(table::column)
    when (statement) {
        is Statement.Select -> {
            if (statement.projection.isEmpty()) throw InvalidStatement("SELECT requires expressions")
            if (statement.limit != null && statement.limit < 0) throw InvalidStatement("Negative LIMIT")
            if (statement.offset != null && statement.offset < 0) throw InvalidStatement("Negative OFFSET")
            statement.projection.forEach {
                scope(it.expression)
                if (table.expressionType(it.expression) == null) throw InvalidStatement("SELECT requires a typed expression")
            }
            noAggregate(statement.where, "WHERE")
            predicate(statement.where, "WHERE")
            statement.groupBy.forEach {
                if (it !is Expr.Column) throw InvalidStatement("GROUP BY currently requires physical columns; use native SQL for computed grouping")
                table.expressionType(it)
            }
            predicate(statement.having, "HAVING")
            statement.orderBy.forEach { scope(it.expression); table.expressionType(it.expression) }
            if (statement.distinct && statement.orderBy.any { order ->
                statement.projection.none { it.expression == order.expression }
            }) throw InvalidStatement("DISTINCT ordering expressions must appear in the projection")
            val aggregate = statement.projection.any { it.expression.hasAggregate() } ||
                statement.having?.hasAggregate() == true || statement.orderBy.any { it.expression.hasAggregate() }
            if (statement.having != null && statement.groupBy.isEmpty() && !aggregate) {
                throw InvalidStatement("HAVING requires grouping or an aggregate")
            }
            if (aggregate || statement.groupBy.isNotEmpty()) {
                fun grouped(expr: Expr) {
                    if (expr in statement.groupBy || expr is Expr.Aggregate) return
                    if (expr is Expr.Column) throw InvalidStatement("Ungrouped column ${expr.id.name}")
                    expr.operands().forEach(::grouped)
                }
                statement.projection.forEach { grouped(it.expression) }
                statement.having?.let(::grouped)
                statement.orderBy.forEach { grouped(it.expression) }
            }
        }
        is Statement.Insert -> {
            assignments(statement.values, insert = true)
            val assigned = statement.values.map { it.column }.toSet()
            if (table.columns.any { !it.type.nullable && !it.autoIncrement && it.id !in assigned }) {
                throw InvalidStatement("INSERT is missing a required column")
            }
            statement.conflict?.let { conflict ->
                if (statement.values.isEmpty()) throw InvalidStatement("Conflict INSERT requires explicit values")
                conflict.target.forEach(table::column)
                if (!table.isUnique(conflict.target)) throw InvalidStatement("Conflict target must match a complete primary or unique key")
                when (val action = conflict.action) {
                    ConflictAction.DoNothing -> Unit
                    is ConflictAction.Update -> {
                        if (action.values.isEmpty()) throw InvalidStatement("Conflict UPDATE requires assignments; use doNothing to ignore")
                        assignments(action.values, incoming = true)
                    }
                }
            }
        }
        is Statement.Update -> {
            if (statement.values.isEmpty()) throw InvalidStatement("UPDATE requires assignments")
            assignments(statement.values)
            noAggregate(statement.where, "WHERE")
            predicate(statement.where, "WHERE")
        }
        is Statement.Delete -> { noAggregate(statement.where, "WHERE"); predicate(statement.where, "WHERE") }
    }
}
