package toasty.model

import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import toasty.core.InvalidResult
import toasty.core.ScalarType
import toasty.core.Value
import toasty.core.ValueType

/** Native database types, explicitly distinct from the existing exact TEXT codecs. */
object NativeUUIDCodec : ValueCodec<UUID> {
    override val type = ValueType(ScalarType.UUID)
    override fun encode(value: UUID): Value = Value.Uuid(value)
    override fun decode(value: Value): UUID = (value as? Value.Uuid)?.value ?: throw InvalidResult("Expected a native UUID")
}

object NativeBigDecimalCodec : ValueCodec<BigDecimal> {
    override val type = ValueType(ScalarType.DECIMAL)
    override fun encode(value: BigDecimal): Value = Value.Decimal(value)
    override fun decode(value: Value): BigDecimal = (value as? Value.Decimal)?.value ?: throw InvalidResult("Expected a native decimal")
}

object NativeInstantCodec : ValueCodec<Instant> {
    override val type = ValueType(ScalarType.INSTANT)
    override fun encode(value: Instant): Value = Value.Instant(value)
    override fun decode(value: Value): Instant = (value as? Value.Instant)?.value ?: throw InvalidResult("Expected a native instant")
}

object NativeLocalDateCodec : ValueCodec<LocalDate> {
    override val type = ValueType(ScalarType.DATE)
    override fun encode(value: LocalDate): Value = Value.Date(value)
    override fun decode(value: Value): LocalDate = (value as? Value.Date)?.value ?: throw InvalidResult("Expected a native date")
}

object NativeLocalDateTimeCodec : ValueCodec<LocalDateTime> {
    override val type = ValueType(ScalarType.DATETIME)
    override fun encode(value: LocalDateTime): Value = Value.DateTime(value)
    override fun decode(value: Value): LocalDateTime = (value as? Value.DateTime)?.value ?: throw InvalidResult("Expected a native local datetime")
}

object NativeTimestampCodec : ValueCodec<Timestamp> by NativeInstantCodec.transform(Timestamp::toInstant, Timestamp::from)
