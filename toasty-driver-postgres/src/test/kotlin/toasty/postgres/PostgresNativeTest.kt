package toasty.postgres

import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.Database
import toasty.core.*
import toasty.model.*
import toasty.runtime.SqlEvent
import toasty.runtime.observed
import toasty.sql.sql
import kotlin.math.abs
import kotlin.test.*

private data class NativeRow(val id: UUID, val amount: BigDecimal, val at: Instant, val date: LocalDate,
    val local: LocalDateTime, val timestamp: Timestamp, val note: UUID?)
private object NativeRows : Table<NativeRow>("native_rows") {
    val id = column("id", NativeUUIDCodec, key = true)
    val amount = column("amount", NativeBigDecimalCodec)
    val at = column("at", NativeInstantCodec)
    val date = column("date", NativeLocalDateCodec)
    val local = column("local", NativeLocalDateTimeCodec)
    val timestamp = column("timestamp", NativeTimestampCodec)
    val note = column("note", NativeUUIDCodec.nullable())
    override fun decode(row: Row<NativeRow>) = NativeRow(row[id], row[amount], row[at], row[date], row[local], row[timestamp], row[note])
}

class PostgresNativeTest {
    @Test
    fun `native UUID numeric dates timestamps and nullable values bind and decode without string guessing`() = runBlocking {
        postgres(rewriteBatches = true) { pool ->
            val connector = PostgresConnector(pool)
            val schema = schemaOf(NativeRows)
            connector.createSchema(schema)
            val db = Database(schema, connector)
            val id = UUID.randomUUID()
            val amount = BigDecimal("12345678901234567890.1234500")
            val instant = Instant.parse("2026-10-29T12:34:56.123456Z")
            val local = LocalDateTime.parse("2026-10-29T12:34:56.123456")
            fun insert(uuid: UUID) = NativeRows.insert {
                it[NativeRows.id] = uuid; it[NativeRows.amount] = amount; it[at] = instant; it[date] = local.toLocalDate()
                it[NativeRows.local] = local; it[timestamp] = Timestamp.from(instant); it[note] = null
            }
            val created = insert(id).returning().one().runOn(db)
            assertEquals(NativeRow(id, amount, instant, local.toLocalDate(), local, Timestamp.from(instant), null), created)
            assertEquals(created, NativeRows.where { NativeRows.id eq id }.one().runOn(db))
            assertEquals(amount, NativeRows.select { NativeRows.amount.min() }.one().runOn(db))
            assertEquals(instant, NativeRows.select { at.max() }.one().runOn(db))
            assertEquals(local.toLocalDate(), NativeRows.select { date.min() }.one().runOn(db))
            assertEquals(local, NativeRows.select { NativeRows.local.max() }.one().runOn(db))
            assertEquals(Timestamp.from(instant), NativeRows.select { timestamp.min() }.one().runOn(db))
            val doubled = NativeRows.select { (NativeRows.amount * BigDecimal("2")).max() }.one().runOn(db)
            assertEquals(0, amount.multiply(BigDecimal("2")).compareTo(doubled))
            assertEquals(1L, NativeRows.where { NativeRows.id eq id }.update { it[NativeRows.amount] = NativeRows.amount + BigDecimal("0.1") }.runOn(db))
            assertEquals(0, amount.add(BigDecimal("0.1")).compareTo(NativeRows.select { NativeRows.amount }.one().runOn(db)))
            assertEquals(id, sql("SELECT ?::uuid").bind(id, NativeUUIDCodec).rows(NativeUUIDCodec).one().runOn(db))
            assertNull(sql("SELECT ?::uuid").bind(null, NativeUUIDCodec.nullable()).rows(NativeUUIDCodec.nullable()).one().runOn(db))
            assertFailsWith<InvalidResult> { sql("SELECT 'not uuid'").rows(NativeUUIDCodec).one().runOn(db) }
            assertFailsWith<InvalidResult> { sql("SELECT 1").rows(NativeBigDecimalCodec).one().runOn(db) }
            assertFailsWith<InvalidResult> { sql("SELECT now()::timestamp").rows(NativeInstantCodec).one().runOn(db) }
            val nanos = Instant.parse("2026-10-29T12:34:56.123456789Z")
            val stored = sql("SELECT ?::timestamptz").bind(nanos, NativeInstantCodec).rows(NativeInstantCodec).one().runOn(db)
            assertEquals(0, stored.nano % 1000)
            assertTrue(abs(Duration.between(nanos, stored).toNanos()) <= 1000)
            val textAmount = BigDecimal("1E+9")
            assertEquals(textAmount, sql("SELECT ?").bind(textAmount, BigDecimalCodec).rows(BigDecimalCodec).one().runOn(db))
            assertTrue(sql("SELECT ? IS NULL").bind(null, StringCodec.nullable()).rows(BooleanCodec).one().runOn(db))
            assertTrue(sql("SELECT ? IS NULL").bind(null, NativeUUIDCodec.nullable()).rows(BooleanCodec).one().runOn(db))
            assertTrue(sql("SELECT ? IS NULL").bind(null, NativeLocalDateTimeCodec.nullable()).rows(BooleanCodec).one().runOn(db))
            assertFailsWith<InvalidStatement> { sql("SELECT ?::bigint").bind(1L).bind(2L).rows(LongCodec).runOn(db) }
            val batchResult = batch(listOf(UUID.randomUUID(), UUID.randomUUID())) { insert(it) }.runOn(db)
            assertEquals(2, batchResult.counts.size)
            assertTrue(batchResult.counts.all { it == BatchCount.Unknown || it == BatchCount.Known(1) })
            assertEquals(3L, sql("SELECT COUNT(*) FROM native_rows").rows(LongCodec).one().runOn(db))
            assertFalse(pool.isClosed)
            pool.connection.use { assertTrue(it.autoCommit) }
        }
    }

    @Test
    fun `PostgreSQL dollar quotes nested comments and escaped strings preserve statement boundaries`() = runBlocking {
        postgres { pool ->
            val db = Database(PostgresConnector(pool))
            assertEquals("semi; COMMIT RETURNING", sql("SELECT \$tag\$semi; COMMIT RETURNING\$tag\$").rows(StringCodec).one().runOn(db))
            assertEquals("line\n; COMMIT", sql("SELECT E'line\\n; COMMIT'").rows(StringCodec).one().runOn(db))
            assertEquals(1L, sql("/* outer /* inner */ ; COMMIT */ SELECT 1::bigint;").rows(LongCodec).one().runOn(db))
            for (text in listOf("SELECT 1; SELECT 2", "COMMIT", "/* unclosed", "SELECT \$tag\$unclosed", "SELECT 'unclosed")) {
                assertFailsWith<InvalidStatement> { sql(text).rows(LongCodec).runOn(db) }
            }
            assertEquals(2L, sql("SELECT 2::bigint").rows(LongCodec).one().runOn(db))
        }
    }

    @Test
    fun `caught server errors force rollback and leave the pooled connection reusable`() = runBlocking {
        postgres { pool ->
            val connector = PostgresConnector(pool)
            val schema = schemaOf(NativeRows)
            connector.createSchema(schema)
            val events = mutableListOf<SqlEvent>()
            val db = Database(schema, connector.observed(events::add))
            assertFailsWith<InvalidTransaction> {
                db.transaction { tx ->
                    sql("INSERT INTO native_rows VALUES (?::uuid, 1, now(), CURRENT_DATE, now()::timestamp, now(), NULL)")
                        .bind(UUID.randomUUID(), NativeUUIDCodec).runOn(tx)
                    assertFailsWith<BackendFailure> { sql("SELECT missing_column FROM native_rows").rows(LongCodec).runOn(tx) }
                }
            }
            assertEquals(0L, sql("SELECT COUNT(*) FROM native_rows").rows(LongCodec).one().runOn(db))
            assertTrue(events.any { it.failure is BackendFailure })
            pool.connection.use { assertTrue(it.autoCommit) }
            assertFalse(pool.isClosed)
        }
    }
}
