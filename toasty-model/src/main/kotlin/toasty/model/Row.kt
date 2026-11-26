package toasty.model

import toasty.core.InvalidResult
import toasty.core.InvalidStatement
import toasty.core.Value

/** A buffered, explicitly selected row. Reading it never uses a connection or reflection. */
class Row<S : Any> internal constructor(private val layout: RowLayout<S>, private val values: List<Value>) {
    operator fun <T> get(field: Field<S, T>): T = layout.read(field, values)
}

internal class RowLayout<S : Any>(fields: List<Field<S, *>>, expectedRoot: Any? = null) {
    val root: Any = fields.firstOrNull()?.let { expectedRoot ?: it.root }
        ?: throw InvalidStatement("A row mapping requires columns")
    val columns: List<Field<S, *>> = fields.toList()
    private val positions = columns.withIndex().associate { it.value to it.index }

    init {
        columns.forEach { it.requireRoot(root) }
        if (columns.map { it.name }.distinct().size != columns.size) throw InvalidStatement("Duplicate mapped column")
        columns.forEach { it.freeze() }
    }

    fun row(values: List<Value>): Row<S> {
        if (values.size != columns.size) throw InvalidResult("Unexpected mapped row width")
        return Row(this, values)
    }

    fun <T> read(field: Field<S, T>, values: List<Value>): T {
        field.requireRoot(root)
        val index = positions[field] ?: throw InvalidResult("Column ${field.name} was not selected")
        return field.codec.decode(values[index])
    }
}

internal class RowProjection<S : Any, R>(val layout: RowLayout<S>, transform: (Row<S>) -> R) :
    Projection<S, R>(layout.root) {
    override val columns = layout.columns
    override val decode: (List<Value>) -> R = { values -> transform(layout.row(values)) }
}

/** Selects the given fields and maps each row by field reference. */
fun <S : Any, R> columns(vararg fields: Field<S, *>, transform: (Row<S>) -> R): Projection<S, R> =
    RowProjection(RowLayout(fields.toList()), transform)

/** Declares exactly which columns a reusable domain mapping consumes. */
fun <S : Any, R> rowMapper(vararg columns: Field<S, *>, transform: (Row<S>) -> R): Projection<S, R> =
    columns(*columns, transform = transform)

fun <S : Any, A> columns(first: Field<S, A>): SingleColumn<S, A> = SingleColumn(first)

fun <S : Any, A, B> columns(first: Field<S, A>, second: Field<S, B>): ColumnPair<S, A, B> =
    ColumnPair(first, second)

fun <S : Any, A, B, C> columns(first: Field<S, A>, second: Field<S, B>, third: Field<S, C>): ColumnTriple<S, A, B, C> =
    ColumnTriple(first, second, third)

class SingleColumn<S : Any, A> internal constructor(private val first: Field<S, A>) {
    fun <R> mapTo(transform: (A) -> R): Projection<S, R> = columns(first) { row -> transform(row[first]) }
}

class ColumnPair<S : Any, A, B> internal constructor(
    private val first: Field<S, A>,
    private val second: Field<S, B>,
) {
    fun <R> mapTo(transform: (A, B) -> R): Projection<S, R> =
        columns(first, second) { row -> transform(row[first], row[second]) }
}

class ColumnTriple<S : Any, A, B, C> internal constructor(
    private val first: Field<S, A>,
    private val second: Field<S, B>,
    private val third: Field<S, C>,
) {
    fun <R> mapTo(transform: (A, B, C) -> R): Projection<S, R> =
        columns(first, second, third) { row -> transform(row[first], row[second], row[third]) }
}

internal fun <S : Any> rowProjection(columns: List<Field<S, *>>, expectedRoot: Any? = null): RowProjection<S, Row<S>> =
    RowProjection(RowLayout(columns, expectedRoot)) { it }
