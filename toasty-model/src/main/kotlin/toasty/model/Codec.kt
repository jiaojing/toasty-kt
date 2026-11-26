package toasty.model

import toasty.core.InvalidResult
import toasty.core.ScalarType
import toasty.core.Value
import toasty.core.ValueType

interface ValueCodec<T> {
    val type: ValueType
    fun encode(value: T): Value
    fun decode(value: Value): T

    /** Explicit bidirectional conversion for domain value types, with the same storage type. */
    fun <D> transform(encode: (D) -> T, decode: (T) -> D): ValueCodec<D> =
        TransformedCodec(this, encode, decode)

    fun nullable(): ValueCodec<T?> = NullableCodec(this)
}

object LongCodec : ValueCodec<Long> {
    override val type = ValueType(ScalarType.LONG)
    override fun encode(value: Long): Value = Value.Int64(value)
    override fun decode(value: Value): Long = (value as? Value.Int64)?.value
        ?: throw InvalidResult("Expected a Long model value")
}

object StringCodec : ValueCodec<String> {
    override val type = ValueType(ScalarType.STRING)
    override fun encode(value: String): Value = Value.Text(value)
    override fun decode(value: Value): String = (value as? Value.Text)?.value
        ?: throw InvalidResult("Expected a String model value")
}

object BooleanCodec : ValueCodec<Boolean> {
    override val type = ValueType(ScalarType.BOOLEAN)
    override fun encode(value: Boolean): Value = Value.Bool(value)
    override fun decode(value: Value): Boolean = (value as? Value.Bool)?.value
        ?: throw InvalidResult("Expected a Boolean model value")
}

private class NullableCodec<T>(private val inner: ValueCodec<T>) : ValueCodec<T?> {
    override val type = inner.type.copy(nullable = true)
    override fun encode(value: T?): Value = if (value == null) Value.Null else inner.encode(value)
    override fun decode(value: Value): T? = if (value == Value.Null) null else inner.decode(value)
}

private class TransformedCodec<T, D>(
    private val inner: ValueCodec<T>,
    private val toStorage: (D) -> T,
    private val toDomain: (T) -> D,
) : ValueCodec<D> {
    override val type = inner.type
    override fun encode(value: D): Value = inner.encode(toStorage(value))
    override fun decode(value: Value): D = toDomain(inner.decode(value))
}

object Codecs {
    val long: ValueCodec<Long> = LongCodec
    val string: ValueCodec<String> = StringCodec
    val boolean: ValueCodec<Boolean> = BooleanCodec
}
