package toasty.model

import toasty.core.ResultColumn
import toasty.core.Value

/** A reusable mapping from named, typed result columns to a Kotlin value. */
class Mapping<R> internal constructor(
    internal val columns: List<ResultColumn>,
    internal val decode: (List<Value>) -> R,
)

/** Declares the output labels and codecs accepted by a raw SQL result mapping. */
fun <R> mapping(
    build: MappingColumns.() -> Projection<MappingColumns, R>
): Mapping<R> {
    val scope = MappingColumns()
    val projection = scope.build()
    projection.requireRoot(scope.root)
    return projection.mapping
}

/** Column declarations available inside [mapping]. */
class MappingColumns internal constructor() : Columns<MappingColumns>() {
    public override fun <T> column(name: String, codec: ValueCodec<T>): Field<MappingColumns, T> = super.column(name, codec)
    public override fun long(name: String): Field<MappingColumns, Long> = super.long(name)
    public override fun string(name: String): Field<MappingColumns, String> = super.string(name)
    public override fun boolean(name: String): Field<MappingColumns, Boolean> = super.boolean(name)
    public override fun int(name: String): Field<MappingColumns, Int> = super.int(name)
    public override fun double(name: String): Field<MappingColumns, Double> = super.double(name)
    public override fun bytes(name: String): Field<MappingColumns, ByteArray> = super.bytes(name)

    public override fun <T, D> Field<MappingColumns, T>.transform(encode: (D) -> T, decode: (T) -> D): Field<MappingColumns, D> =
        transformField(this, encode, decode)

    public override fun <T : Any> Field<MappingColumns, T>.nullable(): Field<MappingColumns, T?> = nullableField(this)
}
