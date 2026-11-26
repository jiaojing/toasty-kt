package toasty.model

import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.Database
import toasty.core.*
import toasty.runtime.SqlEvent
import toasty.runtime.observed
import toasty.sqlite.SqliteConnector
import toasty.sql.sql
import kotlin.test.*

private data class Entry(val id: Long, val name: String)
private object Entries : Table<Entry>("entries") {
    val id = long("id", key = true)
    val name = string("name", unique = true)
    override fun decode(row: Row<Entry>) = Entry(row[id], row[name])
}
private fun entry(id: Long, name: String = "entry $id") = Entries.insert { it[Entries.id] = id; it[Entries.name] = name }

private class Watched(private val delegate: Connector) : Connector by delegate {
    var opened = 0
    var closed = 0
    val operations = mutableListOf<Operation>()
    override suspend fun connect(): Connection {
        val connection = delegate.connect()
        opened++
        return object : Connection by connection {
            override suspend fun close() { try { connection.close() } finally { closed++ } }
            override suspend fun execute(schema: DbSchema, operation: Operation): ExecResponse {
                operations += operation
                return connection.execute(schema, operation)
            }
        }
    }
}

class SqlFoundationIntegrationTest {
    private suspend fun database(block: suspend (Database, Watched, MutableList<SqlEvent>) -> Unit) {
        val path = Files.createTempFile("toasty-foundations-", ".db")
        try {
            val connector = SqliteConnector(path)
            val schema = schemaOf(Entries)
            connector.createSchema(schema)
            val watched = Watched(connector)
            val events = mutableListOf<SqlEvent>()
            block(Database(schema, watched.observed(events::add)), watched, events)
            assertEquals(watched.opened, watched.closed)
        } finally { Files.deleteIfExists(path) }
    }

    @Test
    fun `preview is pure and matches actual SQL parameter order and cardinality probing`() = runBlocking {
        database { db, watched, events ->
            val query = Entries.where { name eq "private-name" }.limit(20).oneOrNull()
            val preview = db.preview(query)
            assertTrue(preview.text.endsWith("LIMIT ?"))
            assertEquals(listOf(Value.Text("private-name"), Value.Int64(2)), preview.parameterSets.single().map { it.value })
            assertEquals(listOf("id", "name"), preview.resultColumns.map { it.name })
            assertFalse("private-name" in preview.toString())
            val raw = "SELECT name FROM entries WHERE id = ?"
            assertEquals(raw, db.preview(sql(raw).bind(1L).rows(StringCodec).one()).text)
            val returning = db.preview(entry(1).returning().one())
            assertTrue("RETURNING" in returning.text && "LIMIT" !in returning.text)
            val included = Entries.select().include(hasMany(Entries.id, Entries.select(), Entries.id))
            assertFailsWith<UnsupportedFeature> { db.preview(included) }
            assertEquals(0, watched.opened)
            assertEquals(emptyList(), events)
            entry(1, "private-name").runOn(db)
            assertEquals(Entry(1, "private-name"), query.runOn(db))
            assertEquals(preview.text, events.last().sql.text)
            assertEquals(preview.parameterSets, events.last().sql.parameterSets)
            assertTrue(events.all { it.failure == null && !it.duration.isNegative() })
        }
    }

    @Test
    fun `observations isolate callback errors and preserve original SQL failures`() = runBlocking {
        database { _, watched, _ ->
            val callback = IllegalStateException("observer failed")
            val db = Database(schemaOf(Entries), watched.observed { throw callback })
            assertEquals(1L, entry(1).runOn(db))
            val failure = assertFailsWith<BackendFailure> { sql("UPDATE missing SET name = 'x'").runOn(db) }
            assertTrue(failure.suppressed.any { it === callback })
        }
    }

    @Test
    fun `table and native SQL batches run once on one atomic connection with per input counts`() = runBlocking {
        database { db, watched, events ->
            val insert = batch(listOf(1L, 2L, 3L)) { entry(it) }
            val preview = db.preview(insert)
            assertEquals(3, preview.parameterSets.size)
            assertEquals(0, watched.opened)
            assertEquals(List(3) { BatchCount.Known(1) }, insert.runOn(db).counts)
            assertEquals(1, watched.opened)
            assertEquals(1, watched.closed)
            assertEquals(1, watched.operations.count { it is Operation.BatchWrite })
            assertEquals(listOf(TransactionAction.BEGIN, TransactionAction.COMMIT), watched.operations.filterIsInstance<Operation.Transaction>().map { it.action })
            assertEquals(1, events.size)
            assertEquals(preview.text, events.single().sql.text)
            assertEquals(3, Entries.select().runOn(db).size)
            val updated = batch(listOf(1L, 99L)) {
                sql("UPDATE entries SET name = 'RETURNING ' || ? WHERE id = ? /* RETURNING */").bind("renamed $it").bind(it)
            }.runOn(db)
            assertEquals(listOf(BatchCount.Known(1), BatchCount.Known(0)), updated.counts)
            assertEquals("RETURNING renamed 1", Entries.where { id eq 1L }.one().runOn(db).name)
        }
    }

    @Test
    fun `empty unsupported reading returning mixed shape and oversized batches do not open connections`() = runBlocking {
        database { db, watched, _ ->
            assertEquals(emptyList(), batch(emptyList<Long>()) { entry(it) }.runOn(db).counts)
            assertFailsWith<InvalidStatement> { db.preview(batch(emptyList<Long>()) { entry(it) }) }
            assertFailsWith<UnsupportedFeature> { batch(listOf(1)) { Entries.select { id }.one() }.runOn(db) }
            assertFailsWith<InvalidStatement> { batch(listOf(1)) { sql("SELECT 1") }.runOn(db) }
            assertFailsWith<InvalidStatement> { batch(listOf(1)) { sql("INSERT INTO entries VALUES (1, 'x') RETURNING id") }.runOn(db) }
            assertFailsWith<InvalidStatement> {
                batch(listOf(1, 2)) { if (it == 1) entry(1) else Entries.where { id eq 1L }.delete() }.runOn(db)
            }
            assertFailsWith<InvalidStatement> {
                batch(listOf(1, 2)) { sql("UPDATE entries SET name = ?").bind(if (it == 1) "x" else "y").let { q -> if (it == 1) q else q.bind(2L) } }.runOn(db)
            }
            val unsupported = object : Connector by watched { override val capabilities = watched.capabilities.copy(batchWrites = false) }
            assertFailsWith<UnsupportedFeature> { batch(listOf(1L)) { entry(it) }.runOn(Database(schemaOf(Entries), unsupported)) }
            val budget = object : Connector by watched { override val capabilities = watched.capabilities.copy(maxBindParameters = 1) }
            assertFailsWith<UnsupportedFeature> { batch(listOf(1L)) { entry(it) }.runOn(Database(schemaOf(Entries), budget)) }
            assertEquals(0, watched.opened)
        }
    }

    @Test
    fun `a failed standalone batch rolls back every successful prefix and reports failure`() = runBlocking {
        database { db, watched, events ->
            assertFailsWith<ConstraintViolation> { batch(listOf(1L, 2L, 3L)) { entry(it, "duplicate") }.runOn(db) }
            assertEquals(listOf(TransactionAction.BEGIN, TransactionAction.ROLLBACK), watched.operations.filterIsInstance<Operation.Transaction>().map { it.action })
            assertTrue(events.single().failure is ConstraintViolation)
            assertEquals(emptyList(), Entries.select().runOn(db))
        }
    }

    @Test
    fun `catching a batch failure inside a transaction cannot commit a successful prefix`() = runBlocking {
        database { db, _, _ ->
            assertFailsWith<InvalidTransaction> {
                db.transaction { tx ->
                    entry(99).runOn(tx)
                    assertFailsWith<ConstraintViolation> { batch(listOf(1L, 2L)) { entry(it, "duplicate") }.runOn(tx) }
                    assertFailsWith<InvalidTransaction> { Entries.select().runOn(tx) }
                }
            }
            assertEquals(emptyList(), Entries.select().runOn(db))
        }
    }

    @Test
    fun `cancellation after the driver batch completes still rolls back the owned transaction`() = runBlocking {
        database { _, watched, _ ->
            val db = Database(schemaOf(Entries), watched.observed { event ->
                if (event.sql.parameterSets.size > 1) throw CancellationException("cancelled observation")
            })
            assertFailsWith<CancellationException> { batch(listOf(1L, 2L)) { entry(it) }.runOn(db) }
            assertEquals(emptyList(), Entries.select().runOn(db))
        }
    }
}
