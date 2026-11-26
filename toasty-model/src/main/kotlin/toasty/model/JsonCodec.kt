package toasty.model

import toasty.core.InvalidResult
import toasty.core.ScalarType
import toasty.core.Value
import toasty.core.ValueType

/** JSON transport text. Use transform with an application serializer; this codec does not parse JSON. */
object JsonCodec : ValueCodec<String> {
    override val type = ValueType(ScalarType.JSON)
    override fun encode(value: String): Value = Value.Json(value)
    override fun decode(value: Value): String = (value as? Value.Json)?.value
        ?: throw InvalidResult("Expected JSON storage")
}
