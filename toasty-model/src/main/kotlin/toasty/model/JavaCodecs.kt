package toasty.model

import java.math.BigDecimal
import java.sql.Timestamp
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import toasty.core.InvalidResult
import toasty.core.Value

/** Exact text representations; no implicit timezone or numeric SQLite affinity. */
object UUIDCodec : ValueCodec<UUID> by TextCodec("UUID", UUID::toString, UUID::fromString)
object BigDecimalCodec : ValueCodec<BigDecimal> by TextCodec("BigDecimal", BigDecimal::toString, ::BigDecimal)
object InstantCodec : ValueCodec<Instant> by TextCodec("Instant", Instant::toString, Instant::parse)
object LocalDateCodec : ValueCodec<LocalDate> by TextCodec("LocalDate", LocalDate::toString, LocalDate::parse)
object LocalDateTimeCodec : ValueCodec<LocalDateTime> by TextCodec("LocalDateTime", LocalDateTime::toString, LocalDateTime::parse)
object TimestampCodec : ValueCodec<Timestamp> by InstantCodec.transform(Timestamp::toInstant, Timestamp::from)

private class TextCodec<T>(
    private val name: String,
    private val format: (T) -> String,
    private val parse: (String) -> T,
) : ValueCodec<T> {
    override val type = StringCodec.type
    override fun encode(value: T): Value = StringCodec.encode(format(value))
    override fun decode(value: Value): T {
        val text = StringCodec.decode(value)
        return try { parse(text) }
        catch (_: IllegalArgumentException) { throw InvalidResult("Invalid $name text") }
        catch (_: DateTimeException) { throw InvalidResult("Invalid $name text") }
    }
}
