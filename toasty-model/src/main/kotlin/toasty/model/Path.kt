package toasty.model

import toasty.core.SelectItem
import toasty.core.Assignment
import toasty.core.ColumnId
import toasty.core.Expr
import toasty.core.InvalidStatement
import toasty.core.Order
import toasty.core.ResultColumn
import toasty.core.Value

abstract class Projection<M : Any, T> internal constructor(internal val root: Any) {
    internal abstract val columns: List<Field<M, *>>
    internal abstract val decode: (List<Value>) -> T

    internal val mapping: Mapping<T> by lazy {
        columns.forEach { it.freeze() }
        Mapping(columns.map { ResultColumn(it.name, it.codec.type) }, decode)
    }

    fun <R> map(transform: (T) -> R): Projection<M, R> {
        columns.forEach { it.freeze() }
        return MappedProjection(this, transform)
    }

    internal fun requireRoot(expected: Any) {
        columns.forEach { it.requireCurrent() }
        if (root !== expected) throw InvalidStatement("Field belongs to another column layout")
    }

    internal fun selectItems(): List<SelectItem> = columns.map {
        val expression = it as? Expression<*, *> ?: throw InvalidStatement("Result field has no SQL expression")
        SelectItem(expression.expression, if (expression is Path<*, *>) null else expression.name)
    }

    internal fun storageColumns(): List<ColumnId> = columns.map {
        (it as? Path<*, *>)?.column ?: throw InvalidStatement("Result field has no physical column")
    }
}

private class MappedProjection<M : Any, T, R>(source: Projection<M, T>, transform: (T) -> R) :
    Projection<M, R>(source.root) {
    override val columns = source.columns
    override val decode: (List<Value>) -> R = { transform(source.decode(it)) }
}

class Path<M : Any, T> internal constructor(root: Any, private val id: ColumnId, codec: ValueCodec<T>) :
    Expression<M, T>(root, id.name, codec) {
    internal val column: ColumnId
        get() {
            requireCurrent(); return id
        }
    internal override val expression: Expr get() = Expr.Column(column)
}

class Predicate<M : Any> internal constructor(internal val root: Any, internal val expression: Expr) {
    infix fun and(other: Predicate<M>): Predicate<M> {
        if (root !== other.root) throw InvalidStatement("Cannot combine predicates from different models")
        return Predicate(root, Expr.And(listOf(expression, other.expression)))
    }

    infix fun or(other: Predicate<M>): Predicate<M> {
        if (root !== other.root) throw InvalidStatement("Cannot combine predicates from different models")
        return Predicate(root, Expr.Or(listOf(expression, other.expression)))
    }

    operator fun not(): Predicate<M> = Predicate(root, Expr.Not(expression))
}

class ModelOrder<M : Any> internal constructor(internal val root: Any, internal val order: Order)

/** A typed row projection with an explicit in-memory result mapper. */
fun <M : Any, A, B, R> projection(
    first: Field<M, A>,
    second: Field<M, B>,
    transform: (A, B) -> R,
): Projection<M, R> = columns(first, second).mapTo(transform)

class Changes<M : Any> internal constructor(private val root: Any) {
    private val assigned = linkedMapOf<ColumnId, Assignment>()
    internal val values: List<Assignment> get() = assigned.values.toList()

    operator fun <T> set(path: Path<M, T>, value: T) {
        path.requireRoot(root)
        assigned[path.column] = Assignment(path.column, path.codec.encode(value))
    }

    operator fun <T> set(path: Path<M, T>, value: Expression<M, out T>) {
        path.requireRoot(root)
        value.requireRoot(root)
        value.freeze()
        assigned[path.column] = Assignment(path.column, value.expression)
    }
}
