package toasty.model

import toasty.core.AggregateFunction
import toasty.core.ArithmeticOperator
import toasty.core.Comparison
import toasty.core.Direction
import toasty.core.Expr
import toasty.core.InvalidStatement
import toasty.core.Order
import toasty.core.Value

/** A typed SQL value, usable in projections, predicates, grouping, and ordering. */
abstract class Expression<M : Any, T> internal constructor(root: Any, name: String, codec: ValueCodec<T>) :
    Field<M, T>(root, name, codec) {
    internal abstract val expression: Expr

    fun alias(name: String): Expression<M, T> {
        freeze()
        return Computed(root, name, codec, expression)
    }

    infix fun eq(value: T): Predicate<M> {
        val encoded = codec.encode(value)
        return Predicate(root, if (encoded == Value.Null) Expr.IsNull(expression) else Expr.Eq(expression, Expr.Literal(encoded)))
    }
    infix fun eq(other: Expression<M, out T?>): Predicate<M> = compare(other) { a, b -> Expr.Eq(a, b) }
    infix fun neq(value: T): Predicate<M> {
        val encoded = codec.encode(value)
        return if (encoded == Value.Null) isNotNull() else compare(Comparison.NE, encoded)
    }
    infix fun neq(other: Expression<M, out T?>): Predicate<M> = compare(other, Comparison.NE)
    infix fun gt(value: T): Predicate<M> = compare(Comparison.GT, codec.encode(value))
    infix fun gte(value: T): Predicate<M> = compare(Comparison.GTE, codec.encode(value))
    infix fun lt(value: T): Predicate<M> = compare(Comparison.LT, codec.encode(value))
    infix fun lte(value: T): Predicate<M> = compare(Comparison.LTE, codec.encode(value))
    infix fun gt(other: Expression<M, out T?>): Predicate<M> = compare(other, Comparison.GT)
    infix fun gte(other: Expression<M, out T?>): Predicate<M> = compare(other, Comparison.GTE)
    infix fun lt(other: Expression<M, out T?>): Predicate<M> = compare(other, Comparison.LT)
    infix fun lte(other: Expression<M, out T?>): Predicate<M> = compare(other, Comparison.LTE)

    fun between(lower: T, upper: T): Predicate<M> = (this gte lower) and (this lte upper)
    fun isNull(): Predicate<M> = Predicate(root, Expr.IsNull(expression))
    fun isNotNull(): Predicate<M> = !isNull()
    fun inList(values: Iterable<T>): Predicate<M> = Predicate(root, Expr.In(expression, values.map(codec::encode)))
    fun notInList(values: Iterable<T>): Predicate<M> = !inList(values)
    fun asc(): ModelOrder<M> = ModelOrder(root, Order(expression, Direction.ASC))
    fun desc(): ModelOrder<M> = ModelOrder(root, Order(expression, Direction.DESC))

    /** COUNT(column) ignores SQL NULL, whereas Table.count() counts rows. */
    fun count(): Expression<M, Long> = aggregate(AggregateFunction.COUNT, LongCodec)
    fun min(): Expression<M, T?> = aggregate(AggregateFunction.MIN, codec.nullable())
    fun max(): Expression<M, T?> = aggregate(AggregateFunction.MAX, codec.nullable())

    internal fun operand(other: Expression<M, *>): Expr {
        other.requireRoot(root)
        other.freeze()
        return other.expression
    }
    internal fun arithmetic(operator: ArithmeticOperator, right: Expr): Expression<M, T> {
        freeze()
        return Computed(root, "expression", codec, Expr.Arithmetic(expression, operator, right))
    }
    private fun <R> aggregate(function: AggregateFunction, result: ValueCodec<R>): Expression<M, R> {
        freeze()
        return Computed(root, "${function.name.lowercase()}_$name", result, Expr.Aggregate(function, expression))
    }
    private fun compare(operator: Comparison, value: Value): Predicate<M> {
        if (value == Value.Null) throw InvalidStatement("Use isNull/isNotNull to test SQL NULL")
        return Predicate(root, Expr.Compare(expression, operator, Expr.Literal(value)))
    }
    private fun compare(other: Expression<M, *>, operator: Comparison): Predicate<M> =
        compare(other) { a, b -> Expr.Compare(a, operator, b) }
    private fun compare(other: Expression<M, *>, build: (Expr, Expr) -> Expr): Predicate<M> =
        Predicate(root, build(expression, operand(other)))
}

internal class Computed<M : Any, T>(root: Any, name: String, codec: ValueCodec<T>, override val expression: Expr) :
    Expression<M, T>(root, name, codec)

/** COUNT(*) in this table's query scope. */
fun <M : Any> Table<M>.count(): Expression<M, Long> = Computed(root, "count", LongCodec, Expr.Aggregate(AggregateFunction.COUNT))

/** SQL pattern semantics; '%' and '_' remain wildcards, and case rules belong to the backend. */
fun <M : Any> Expression<M, out String?>.like(pattern: String, escape: Char = '\\'): Predicate<M> =
    Predicate(root, Expr.Like(expression, pattern, escape))

/** Numeric SQL operators retain the left codec; backend overflow and NULL rules apply. */
operator fun <M : Any, T : Number?> Expression<M, T>.plus(value: T): Expression<M, T> =
    arithmetic(ArithmeticOperator.ADD, Expr.Literal(codec.encode(value)))
operator fun <M : Any, T : Number?> Expression<M, T>.plus(other: Expression<M, out T>): Expression<M, T> =
    arithmetic(ArithmeticOperator.ADD, operand(other))

operator fun <M : Any, T : Number?> Expression<M, T>.minus(value: T): Expression<M, T> =
    arithmetic(ArithmeticOperator.SUBTRACT, Expr.Literal(codec.encode(value)))
operator fun <M : Any, T : Number?> Expression<M, T>.minus(other: Expression<M, out T>): Expression<M, T> =
    arithmetic(ArithmeticOperator.SUBTRACT, operand(other))

operator fun <M : Any, T : Number?> Expression<M, T>.times(value: T): Expression<M, T> =
    arithmetic(ArithmeticOperator.MULTIPLY, Expr.Literal(codec.encode(value)))
operator fun <M : Any, T : Number?> Expression<M, T>.times(other: Expression<M, out T>): Expression<M, T> =
    arithmetic(ArithmeticOperator.MULTIPLY, operand(other))
