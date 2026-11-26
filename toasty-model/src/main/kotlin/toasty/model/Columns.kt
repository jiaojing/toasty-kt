package toasty.model

import toasty.core.InvalidResult
import toasty.core.InvalidSchema
import toasty.core.Value

private enum class FieldState { DECLARED, FROZEN, REPLACED }

/** A named, typed value in a row. It does not require a physical database column. */
open class Field<S : Any, T> internal constructor(
    root: Any,
    val name: String,
    private val valueCodec: ValueCodec<T>,
) : Projection<S, T>(root) {
    @Volatile
    private var state = FieldState.DECLARED

    /** The same conversion used by this field, reusable for explicit SQL parameters and results. */
    val codec: ValueCodec<T>
        get() {
            requireCurrent(); return valueCodec
        }

    init {
        if (name.isBlank() || '\u0000' in name) throw InvalidSchema("Invalid result column name")
    }

    override val columns: List<Field<S, *>> = listOf(this)
    override val decode: (List<Value>) -> T = { values ->
        if (values.size != 1) throw InvalidResult("Unexpected projection width")
        codec.decode(values.single())
    }

    internal fun requireCurrent() {
        if (state == FieldState.REPLACED) throw InvalidSchema("Column $name was replaced; use the field returned by its declaration modifier")
    }

    internal fun requireMutable() {
        requireCurrent()
        if (state == FieldState.FROZEN) throw InvalidSchema("Column $name has already been used by a projection")
    }

    @Synchronized
    internal fun freeze() {
        requireCurrent(); state = FieldState.FROZEN
    }

    @Synchronized
    internal fun replaced() {
        requireMutable(); state = FieldState.REPLACED
    }
}

/** A row layout: names and codecs, without a table name, schema registration, or persistence. */
abstract class Columns<S : Any> protected constructor() {
    internal val root = Any()
    private val declared = linkedMapOf<String, Field<S, *>>()
    private var rows: RowProjection<S, Row<S>>? = null

    protected open fun <T> column(name: String, codec: ValueCodec<T>): Field<S, T> =
        register(Field(root, name, codec))

    protected open fun long(name: String): Field<S, Long> = column(name, LongCodec)
    protected open fun string(name: String): Field<S, String> = column(name, StringCodec)
    protected open fun boolean(name: String): Field<S, Boolean> = column(name, BooleanCodec)
    protected open fun int(name: String): Field<S, Int> = column(name, IntCodec)
    protected open fun double(name: String): Field<S, Double> = column(name, DoubleCodec)
    protected open fun bytes(name: String): Field<S, ByteArray> = column(name, BytesCodec)

    /** Replaces this declaration's domain conversion while retaining its storage representation. */
    protected open fun <T, D> Field<S, T>.transform(encode: (D) -> T, decode: (T) -> D): Field<S, D> =
        transformField(this, encode, decode)

    protected open fun <T, D> transformField(field: Field<S, T>, encode: (D) -> T, decode: (T) -> D): Field<S, D> =
        replace(field, Field(root, field.name, field.codec.transform(encode, decode)))

    /** Changes this declaration before use, returning a new field whose Kotlin type is nullable. */
    protected open fun <T : Any> Field<S, T>.nullable(): Field<S, T?> = nullableField(this)

    protected open fun <T : Any> nullableField(field: Field<S, T>): Field<S, T?> =
        replace(field, Field(root, field.name, field.codec.nullable()))

    @Synchronized
    internal fun requireDeclared(field: Field<S, *>) {
        field.requireCurrent()
        if (declared[field.name] !== field) throw InvalidSchema("Column is not the current declaration in this layout")
    }

    @Synchronized
    internal fun <F : Field<S, *>> replace(previous: Field<S, *>, replacement: F, updateSchema: () -> Unit = {}): F =
        synchronized(previous) {
            if (rows != null) throw InvalidSchema("Column layout has already been frozen")
            requireDeclared(previous)
            previous.requireMutable()
            replacement.requireRoot(root)
            if (replacement.name != previous.name) throw InvalidSchema("Column replacement must preserve its name")
            updateSchema()
            declared[previous.name] = replacement
            previous.replaced()
            replacement
        }

    @Synchronized
    internal fun <F : Field<S, *>> register(field: F): F {
        if (rows != null) throw InvalidSchema("Column layout has already been frozen")
        field.requireRoot(root)
        if (field.name in declared) throw InvalidSchema("Duplicate column ${field.name}")
        declared[field.name] = field
        return field
    }

    /** Uses all declared columns. Use columns(...) to select an explicit subset. */
    fun <R> mapper(transform: (Row<S>) -> R): Projection<S, R> = RowProjection(rowMapping().layout, transform)

    @Synchronized
    internal open fun rowMapping(): RowProjection<S, Row<S>> =
        rows ?: rowProjection(declared.values.toList()).also { rows = it }
}
