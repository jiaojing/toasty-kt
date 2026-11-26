package toasty.model

import java.math.BigDecimal
import java.nio.file.Files
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.Database
import toasty.core.InvalidResult
import toasty.core.InvalidStatement
import toasty.core.Value
import toasty.sqlite.SqliteConnector
import toasty.sql.sql
import kotlin.test.*

private data class Sample(
    val id: Int, val ratio: Double, val bytes: ByteArray, val uuid: UUID, val amount: BigDecimal,
    val instant: Instant, val date: LocalDate, val local: LocalDateTime, val timestamp: Timestamp, val optional: Double?,
)
private object Samples : Table<Sample>("samples") {
    val id = int("id", key = true)
    val ratio = double("ratio")
    val bytes = bytes("bytes")
    val uuid = column("uuid", UUIDCodec)
    val amount = column("amount", BigDecimalCodec)
    val instant = column("instant", InstantCodec)
    val date = column("date", LocalDateCodec)
    val local = column("local", LocalDateTimeCodec)
    val timestamp = column("timestamp", TimestampCodec)
    val optional = double("optional").nullable()
    override fun decode(row: Row<Sample>) = Sample(row[id], row[ratio], row[bytes], row[uuid], row[amount],
        row[instant], row[date], row[local], row[timestamp], row[optional])
}

class CodecIntegrationTest {
    private suspend fun database(block: suspend (Database) -> Unit) {
        val path = Files.createTempFile("toasty-codecs-", ".db")
        try {
            val connector = SqliteConnector(path)
            val schema = schemaOf(Samples)
            connector.createSchema(schema)
            block(Database(schema, connector))
        } finally { Files.deleteIfExists(path) }
    }

    @Test
    fun `table SQL parameters and default mapping share exact scalar and temporal codecs`() = runBlocking {
        database { db ->
            val bytes = byteArrayOf(0, 1, -1)
            val instant = Instant.parse("2026-10-29T12:34:56.123456789Z")
            val uuid = UUID.fromString("c42d0c10-3879-49a5-b1ee-4a0272016c6e")
            val amount = BigDecimal("12345678901234567890.1234500")
            val local = LocalDateTime.parse("2026-10-29T12:34:56.123456789")
            val timestamp = Timestamp.from(instant)
            val command = Samples.insert {
                it[id] = Int.MAX_VALUE; it[ratio] = 1.25; it[Samples.bytes] = bytes; it[Samples.uuid] = uuid
                it[Samples.amount] = amount; it[Samples.instant] = instant; it[date] = local.toLocalDate()
                it[Samples.local] = local; it[Samples.timestamp] = timestamp; it[optional] = null
            }
            bytes[0] = 99
            timestamp.nanos = 0
            command.runOn(db)
            val row = sql("SELECT * FROM samples WHERE id = ?").bind(Int.MAX_VALUE).rows(Samples).one().runOn(db)
            assertEquals(Int.MAX_VALUE, row.id)
            assertEquals(1.25, row.ratio)
            assertContentEquals(byteArrayOf(0, 1, -1), row.bytes)
            assertEquals(uuid, row.uuid)
            assertEquals(amount, row.amount)
            assertEquals(Int.MAX_VALUE, Samples.select { id.max() }.one().runOn(db))
            assertEquals(amount, Samples.select { Samples.amount.min() }.one().runOn(db))
            assertFailsWith<InvalidStatement> { db.preview(Samples.select { Samples.amount + BigDecimal.ONE }) }
            assertFailsWith<InvalidResult> { Samples.select { id + 1 }.one().runOn(db) }
            assertEquals(instant, row.instant)
            assertEquals(local.toLocalDate(), row.date)
            assertEquals(local, row.local)
            assertEquals(Timestamp.from(instant), row.timestamp)
            assertNull(row.optional)
            assertEquals(1L, Samples.where { id eq Int.MAX_VALUE }.update { it[optional] = 2.5 }.runOn(db))
            assertEquals(2.5, Samples.select { optional }.one().runOn(db))
            assertEquals(amount, sql("SELECT ?").bind(amount, BigDecimalCodec).rows(BigDecimalCodec).one().runOn(db))
            val exponent = BigDecimal("1E+9")
            assertEquals(exponent, BigDecimalCodec.decode(BigDecimalCodec.encode(exponent)))
        }
    }

    @Test
    fun `invalid ranges nonfinite numbers storage kinds and domain text fail explicitly`() = runBlocking {
        for (number in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertFailsWith<IllegalArgumentException> { DoubleCodec.encode(number) }
        }
        database { db ->
            assertFailsWith<InvalidResult> { sql("SELECT 2147483648").rows(IntCodec).one().runOn(db) }
            assertFailsWith<InvalidResult> { sql("SELECT -2147483649").rows(IntCodec).one().runOn(db) }
            assertFailsWith<InvalidResult> { sql("SELECT '1.25'").rows(DoubleCodec).one().runOn(db) }
            assertFailsWith<InvalidResult> { sql("SELECT 1").rows(DoubleCodec).one().runOn(db) }
            assertFailsWith<InvalidResult> { sql("SELECT 'bytes'").rows(BytesCodec).one().runOn(db) }
            assertFailsWith<InvalidResult> { sql("SELECT 'bad'").rows(UUIDCodec).one().runOn(db) }
            assertFailsWith<InvalidResult> { sql("SELECT 'bad'").rows(BigDecimalCodec).one().runOn(db) }
            assertFailsWith<InvalidResult> { sql("SELECT 'bad'").rows(InstantCodec).one().runOn(db) }
            assertNull(sql("SELECT NULL").rows(DoubleCodec.nullable()).one().runOn(db))
        }
    }

    @Test
    fun `binary storage has snapshot and content equality semantics`() {
        val input = byteArrayOf(1, 2)
        val stored = Value.Bytes(input)
        val hash = stored.hashCode()
        input[0] = 9
        BytesCodec.decode(stored)[0] = 8
        assertEquals(Value.Bytes(byteArrayOf(1, 2)), stored)
        assertEquals(hash, stored.hashCode())
        assertContentEquals(byteArrayOf(1, 2), BytesCodec.decode(stored))
    }
}
