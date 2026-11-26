package toasty.model

import toasty.core.InvalidResult
import toasty.core.ScalarType
import toasty.core.Value
import toasty.core.ValueType

object IntCodec : ValueCodec<Int> {
    override val type = LongCodec.type
    override fun encode(value: Int): Value = LongCodec.encode(value.toLong())
    override fun decode(value: Value): Int {
        val number = LongCodec.decode(value)
        if (number !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) throw InvalidResult("Integer is outside the Int range")
        return number.toInt()
    }
}

object DoubleCodec : ValueCodec<Double> {
    override val type = ValueType(ScalarType.DOUBLE)
    override fun encode(value: Double): Value = Value.Float64(value)
    override fun decode(value: Value): Double = (value as? Value.Float64)?.value
        ?: throw InvalidResult("Expected a Double model value")
}

object BytesCodec : ValueCodec<ByteArray> {
    override val type = ValueType(ScalarType.BYTES)
    override fun encode(value: ByteArray): Value = Value.Bytes(value)
    override fun decode(value: Value): ByteArray = (value as? Value.Bytes)?.value
        ?: throw InvalidResult("Expected a binary model value")
}
