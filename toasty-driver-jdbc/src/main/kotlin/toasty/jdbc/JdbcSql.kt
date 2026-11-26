package toasty.jdbc

import toasty.core.*

/** SQL and bind parameters are produced together, preserving placeholder order. */
internal fun serialize(schema: DbSchema, statement: Statement, dialect: JdbcDialect): SqlPreview {
    val table = schema.table(statement.table)
    fun quote(name: String) = dialect.quote(name)
    val parameters = mutableListOf<TypedValue>()
    var conflictUpdate = false
    val targetAlias = quote("toasty_current")

    fun bind(value: Value, type: ValueType): String {
        parameters += TypedValue(type, value)
        return "?"
    }

    fun expression(expr: Expr): String = when (expr) {
        is Expr.Column -> (if (conflictUpdate) "$targetAlias." else "") + quote(expr.id.name)
        is Expr.Incoming -> "${quote("excluded")}.${quote(expr.id.name)}"
        is Expr.Literal -> when (val value = expr.value) {
            is Value.Int64 -> bind(value, ValueType(ScalarType.LONG))
            is Value.Text -> bind(value, ValueType(ScalarType.STRING))
            is Value.Bool -> bind(value, ValueType(ScalarType.BOOLEAN))
            is Value.Float64 -> bind(value, ValueType(ScalarType.DOUBLE))
            is Value.Bytes -> bind(value, ValueType(ScalarType.BYTES))
            is Value.Uuid -> bind(value, ValueType(ScalarType.UUID))
            is Value.Decimal -> bind(value, ValueType(ScalarType.DECIMAL))
            is Value.Instant -> bind(value, ValueType(ScalarType.INSTANT))
            is Value.Date -> bind(value, ValueType(ScalarType.DATE))
            is Value.DateTime -> bind(value, ValueType(ScalarType.DATETIME))
            is Value.Json -> bind(value, ValueType(ScalarType.JSON))
            Value.Null -> "NULL"
        }
        is Expr.Aggregate -> "${expr.function.name}(${expr.operand?.let(::expression) ?: "*"})"
        is Expr.Arithmetic -> {
            val operator = when (expr.operator) {
                ArithmeticOperator.ADD -> "+"
                ArithmeticOperator.SUBTRACT -> "-"
                ArithmeticOperator.MULTIPLY -> "*"
            }
            "(${expression(expr.left)} $operator ${expression(expr.right)})"
        }
        is Expr.Eq -> "(${expression(expr.left)} = ${expression(expr.right)})"
        is Expr.Compare -> {
            val operator = when (expr.operator) {
                Comparison.NE -> "<>"
                Comparison.GT -> ">"
                Comparison.GTE -> ">="
                Comparison.LT -> "<"
                Comparison.LTE -> "<="
            }
            "(${expression(expr.left)} $operator ${expression(expr.right)})"
        }
        is Expr.And -> expr.predicates.joinToString(" AND ", "(", ")", transform = ::expression)
        is Expr.Or -> expr.predicates.joinToString(" OR ", "(", ")", transform = ::expression)
        is Expr.Not -> "(NOT ${expression(expr.operand)})"
        is Expr.IsNull -> "(${expression(expr.operand)} IS NULL)"
        is Expr.In -> if (expr.values.isEmpty()) "(0 = 1)" else {
            "(${expression(expr.operand)} IN " + expr.values.joinToString(", ", "(", "))") {
                expression(Expr.Literal(it))
            }
        }
        is Expr.Like -> "(${expression(expr.operand)} LIKE ${expression(Expr.Literal(Value.Text(expr.pattern)))}" +
            " ESCAPE ${expression(Expr.Literal(Value.Text(expr.escape.toString())))})"
    }

    fun where(expr: Expr?): String = expr?.let { " WHERE ${expression(it)}" }.orEmpty()
    fun assigned(value: Assignment): String = when (val expr = value.expression) {
        is Expr.Literal -> bind(expr.value, table.column(value.column).type)
        else -> expression(expr)
    }
    fun assignment(value: Assignment): String = "${quote(value.column.name)} = ${assigned(value)}"

    val text = when (statement) {
        is Statement.Select -> buildString {
            append("SELECT ")
            if (statement.distinct) append("DISTINCT ")
            append(statement.projection.joinToString { expression(it.expression) + (it.alias?.let { name -> " AS ${quote(name)}" } ?: "") })
            append(" FROM ${quote(table.id.name)}")
            append(where(statement.where))
            if (statement.groupBy.isNotEmpty()) append(statement.groupBy.joinToString(", ", " GROUP BY ", transform = ::expression))
            statement.having?.let { append(" HAVING ${expression(it)}") }
            if (statement.orderBy.isNotEmpty()) {
                append(" ORDER BY ")
                append(statement.orderBy.joinToString { order ->
                    // Refer to the selected expression once, including when it contains bind parameters.
                    val value = if (statement.distinct) {
                        (statement.projection.indexOfFirst { it.expression == order.expression } + 1).toString()
                    } else expression(order.expression)
                    "$value ${order.direction.name}"
                })
            }
            statement.limit?.let {
                append(" LIMIT ${bind(Value.Int64(it.toLong()), ValueType(ScalarType.LONG))}")
            }
            if (statement.limit == null && statement.offset != null && dialect.offsetRequiresLimit) append(" LIMIT -1")
            statement.offset?.let {
                append(" OFFSET ${bind(Value.Int64(it.toLong()), ValueType(ScalarType.LONG))}")
            }
        }
        is Statement.Insert -> buildString {
            append("INSERT INTO ${quote(table.id.name)}")
            if (statement.conflict?.action is ConflictAction.Update) append(" AS $targetAlias")
            if (statement.values.isEmpty()) {
                append(" DEFAULT VALUES")
            } else {
                append(statement.values.joinToString(", ", " (", ")") { quote(it.column.name) })
                append(statement.values.joinToString(", ", " VALUES (", ")") {
                    assigned(it)
                })
            }
            statement.conflict?.let { conflict ->
                append(conflict.target.joinToString(", ", " ON CONFLICT (", ")") { quote(it.name) })
                when (val action = conflict.action) {
                    ConflictAction.DoNothing -> append(" DO NOTHING")
                    is ConflictAction.Update -> {
                        conflictUpdate = true
                        append(action.values.joinToString(", ", " DO UPDATE SET ", transform = ::assignment))
                        conflictUpdate = false
                    }
                }
            }
        }
        is Statement.Update -> "UPDATE ${quote(table.id.name)} SET " +
            statement.values.joinToString(transform = ::assignment) + where(statement.where)
        is Statement.Delete -> "DELETE FROM ${quote(table.id.name)}" + where(statement.where)
    }
    val columns = statement.returningColumns()
    val suffix = if (statement !is Statement.Select && columns.isNotEmpty()) {
        columns.joinToString(", ", " RETURNING ") { quote(it.name) }
    } else ""
    return SqlPreview(text + suffix, listOf(parameters), schema.resultColumns(statement))
}


internal fun previewSql(schema: DbSchema, operation: Operation, dialect: JdbcDialect): SqlPreview {
    dialect.capabilities.requireSupported(operation)
    val preview = when (operation) {
        is Operation.QuerySql -> {
            schema.validate(operation.statement)
            serialize(schema, operation.statement, dialect)
        }
        is Operation.RawSql -> {
            dialect.validateSql(operation.statement.text)
            SqlPreview(operation.statement.text, listOf(operation.statement.parameters), operation.statement.returning.orEmpty())
        }
        is Operation.BatchWrite -> {
            if (operation.batch.statements.isEmpty()) throw InvalidStatement("An empty batch has no SQL to preview")
            val rows = operation.batch.statements.map {
                if (it is Operation.RawSql) dialect.validateSql(it.statement.text, batch = true)
                previewSql(schema, it, dialect)
            }
            val first = rows.first()
            val types = first.parameterSets.single().map { it.type.scalar }
            if (rows.any { it.text != first.text || it.parameterSets.single().map { p -> p.type.scalar } != types }) {
                throw InvalidStatement("A batch requires the same SQL and parameter types for every row")
            }
            SqlPreview(first.text, rows.map { it.parameterSets.single() })
        }
        is Operation.Transaction -> throw UnsupportedFeature("transaction SQL preview")
    }
    if (dialect.capabilities.maxBindParameters?.let { maximum -> preview.parameterSets.any { it.size > maximum } } == true) {
        throw UnsupportedFeature("binding parameter budget")
    }
    (preview.parameterSets.flatten().map { it.type } + preview.resultColumns.map { it.type }).forEach { dialect.typeName(it.scalar) }
    return preview
}
