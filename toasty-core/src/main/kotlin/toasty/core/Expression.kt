package toasty.core

/** Storage types are derived from the expression tree, never supplied by the caller. */
internal fun TableDef.expressionType(expr: Expr): ValueType? {
    fun type(e: Expr) = expressionType(e)
    fun compatible(left: Expr, right: Expr): Pair<ValueType, ValueType> {
        val a = type(left) ?: throw InvalidStatement("Use IsNull to test SQL NULL")
        val b = type(right) ?: throw InvalidStatement("Use IsNull to test SQL NULL")
        if (a.scalar != b.scalar) throw InvalidStatement("Incompatible expression operands")
        return a to b
    }
    return when (expr) {
        is Expr.Column -> column(expr.id).type
        is Expr.Incoming -> column(expr.id).type
        is Expr.Literal -> expr.value.storageType()
        is Expr.Eq, is Expr.Compare -> {
            val (a, b) = if (expr is Expr.Eq) compatible(expr.left, expr.right) else {
                expr as Expr.Compare
                compatible(expr.left, expr.right)
            }
            if (a.scalar == ScalarType.JSON) throw InvalidStatement("Use native SQL for JSON comparisons")
            if (expr is Expr.Compare && expr.operator != Comparison.NE && a.scalar in setOf(ScalarType.BOOLEAN, ScalarType.BYTES)) {
                throw InvalidStatement("Storage type ${a.scalar} does not support ordered comparisons")
            }
            ValueType(ScalarType.BOOLEAN, a.nullable || b.nullable)
        }
        is Expr.And, is Expr.Or -> {
            val predicates = if (expr is Expr.And) expr.predicates else (expr as Expr.Or).predicates
            if (predicates.isEmpty()) throw InvalidStatement("Boolean combination requires predicates")
            val types = predicates.map(::type)
            if (types.any { it?.scalar != ScalarType.BOOLEAN }) throw InvalidStatement("Boolean combination requires boolean predicates")
            ValueType(ScalarType.BOOLEAN, types.any { it?.nullable == true })
        }
        is Expr.Not -> type(expr.operand).also {
            if (it?.scalar != ScalarType.BOOLEAN) throw InvalidStatement("NOT requires a boolean predicate")
        }
        is Expr.IsNull -> { type(expr.operand); ValueType(ScalarType.BOOLEAN) }
        is Expr.In -> {
            val t = type(expr.operand) ?: throw InvalidStatement("IN requires a typed operand")
            if (t.scalar == ScalarType.JSON && expr.values.isNotEmpty()) throw InvalidStatement("Use native SQL for JSON comparisons")
            if (expr.values.any { it != Value.Null && !t.copy(nullable = false).accepts(it) }) throw InvalidStatement("Incompatible IN values")
            ValueType(ScalarType.BOOLEAN, expr.values.isNotEmpty() && (t.nullable || Value.Null in expr.values))
        }
        is Expr.Like -> {
            val t = type(expr.operand)
            if (t?.scalar != ScalarType.STRING) throw InvalidStatement("LIKE requires a text operand")
            if (expr.escape == '\u0000' || expr.escape.isSurrogate()) throw InvalidStatement("LIKE escape requires one non-NUL Unicode character")
            ValueType(ScalarType.BOOLEAN, t.nullable)
        }
        is Expr.Aggregate -> {
            if (expr.operand?.hasAggregate() == true) throw InvalidStatement("Nested aggregates are not supported")
            val t = expr.operand?.let(::type)
            when (expr.function) {
                AggregateFunction.COUNT -> ValueType(ScalarType.LONG)
                AggregateFunction.MIN, AggregateFunction.MAX -> {
                    if (t == null || t.scalar !in setOf(ScalarType.LONG, ScalarType.DOUBLE, ScalarType.STRING,
                            ScalarType.DECIMAL, ScalarType.INSTANT, ScalarType.DATE, ScalarType.DATETIME)) {
                        throw InvalidStatement("MIN/MAX require an ordered scalar expression")
                    }
                    t.copy(nullable = true)
                }
            }
        }
        is Expr.Arithmetic -> {
            val left = type(expr.left)
            val right = type(expr.right)
            val a = left ?: right ?: throw InvalidStatement("Arithmetic requires a typed operand")
            val b = right ?: a
            if (a.scalar != b.scalar) throw InvalidStatement("Incompatible arithmetic operands")
            if (a.scalar !in setOf(ScalarType.LONG, ScalarType.DOUBLE, ScalarType.DECIMAL)) {
                throw InvalidStatement("Arithmetic requires matching numeric storage types")
            }
            a.copy(nullable = left == null || right == null || a.nullable || b.nullable)
        }
    }
}

internal fun Value.storageType(): ValueType? = when (this) {
    is Value.Int64 -> ScalarType.LONG
    is Value.Text -> ScalarType.STRING
    is Value.Bool -> ScalarType.BOOLEAN
    is Value.Float64 -> ScalarType.DOUBLE
    is Value.Bytes -> ScalarType.BYTES
    is Value.Uuid -> ScalarType.UUID
    is Value.Decimal -> ScalarType.DECIMAL
    is Value.Instant -> ScalarType.INSTANT
    is Value.Date -> ScalarType.DATE
    is Value.DateTime -> ScalarType.DATETIME
    is Value.Json -> ScalarType.JSON
    Value.Null -> null
}?.let(::ValueType)

internal fun Expr.operands(): List<Expr> = when (this) {
    is Expr.Column, is Expr.Incoming, is Expr.Literal -> emptyList()
    is Expr.Eq -> listOf(left, right)
    is Expr.Compare -> listOf(left, right)
    is Expr.Arithmetic -> listOf(left, right)
    is Expr.And -> predicates
    is Expr.Or -> predicates
    is Expr.Not -> listOf(operand)
    is Expr.IsNull -> listOf(operand)
    is Expr.In -> listOf(operand)
    is Expr.Like -> listOf(operand)
    is Expr.Aggregate -> listOfNotNull(operand)
}

internal fun Expr.hasAggregate(): Boolean = this is Expr.Aggregate || operands().any { it.hasAggregate() }

/** Used by dependent reads: appending a hidden key must not change grouping semantics. */
fun Statement.Select.isGrouped(): Boolean = groupBy.isNotEmpty() || having != null ||
    projection.any { it.expression.hasAggregate() } || orderBy.any { it.expression.hasAggregate() }
