package toasty.testing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import toasty.Database
import toasty.core.*
import toasty.model.*
import kotlin.test.*

private data class Entry(val id: Long, val code: String, val label: String, val total: Long, val note: String?)

// The real table name deliberately collides with SQL's incoming-row namespace.
private object Entries : Table<Entry>("excluded") {
    val id = long("id", key = true, auto = true)
    val code = string("code", unique = true)
    val label = string("label", unique = true)
    val total = long("total")
    val note = string("note", unique = true).nullable()
    override fun decode(row: Row<Entry>) = Entry(row[id], row[code], row[label], row[total], row[note])
}

private fun entry(code: String, label: String, total: Long = 0, note: String? = null, id: Long? = null) = Entries.insert {
    if (id != null) it[Entries.id] = id
    it[Entries.code] = code
    it[Entries.label] = label
    it[Entries.total] = total
    it[Entries.note] = note
}

/** Native conflict behavior, shared by every SQL adapter. */
abstract class InsertConflictContract {
    protected abstract suspend fun database(schema: DbSchema, block: suspend (Database) -> Unit)
    protected open suspend fun concurrentDatabase(schema: DbSchema, block: suspend (Database) -> Unit) = database(schema, block)

    @Test
    fun `targeted ignore preserves records and returns only inserted rows`() = runBlocking {
        database(schemaOf(Entries)) { db ->
            val base = entry("dev", "original", 10, "saved")
            val target = base.onConflict(Entries.code)
            assertEquals(emptyList(), Entries.select().runOn(db))
            val original = target.doNothing().returning().one().runOn(db)
            val ignore = entry("dev", "replacement", 99).onConflict(Entries.code).doNothing()
            assertEquals(0L, ignore.runOn(db))
            assertEquals(emptyList(), ignore.returning().runOn(db))
            assertNull(ignore.returning().oneOrNull().runOn(db))
            assertFailsWith<RecordNotFound> { ignore.returning().one().runOn(db) }
            assertEquals(original, Entries.where { code eq "dev" }.one().runOn(db))
            assertEquals(1L, entry("ops", "other").onConflict(Entries.code).doNothing().runOn(db))
            assertEquals("new", entry("new", "new").onConflict(Entries.code).doNothing().returning(Entries.code).one().runOn(db))
            // Building the conflict branch never changes the original ordinary insert.
            assertFailsWith<ConstraintViolation> { base.runOn(db) }
        }
    }

    @Test
    fun `conflict updates distinguish stored and incoming values and preserve unspecified fields`() = runBlocking {
        database(schemaOf(Entries)) { db ->
            val original = entry("dev", "original", 10, "saved").returning().one().runOn(db)
            val insert = entry("dev", "replacement", 5)
            val change = insert.onConflict(Entries.code).doUpdate {
                it[Entries.label] = incoming(Entries.label)
                it[Entries.total] = Entries.total + incoming(Entries.total) + 7L
                it[Entries.note] = incoming(Entries.note)
            }
            val preview = db.preview(change.returning().one())
            assertEquals(listOf(Value.Text("dev"), Value.Text("replacement"), Value.Int64(5), Value.Null, Value.Int64(7)),
                preview.parameterSets.single().map { it.value })
            assertFalse("LIMIT" in preview.text)
            val changed = change.returning().one().runOn(db)
            assertEquals(original.copy(label = "replacement", total = 22, note = null), changed)
            assertEquals(original.copy(label = "original", total = 10, note = "saved"), original)
            val mapper = projection(Entries.id, Entries.total) { id, total -> id to total }
            assertEquals(original.id to 12L, entry("dev", "unused", 2).onConflict(Entries.code).doUpdate {
                it[Entries.total] = incoming(Entries.total) + 10L
            }.returning(mapper).one().runOn(db))
            // A primary-key target is independent of the proposed value of a different unique column.
            assertEquals(1L, entry("not-applied", "also-not-applied", 3, id = original.id)
                .onConflict(Entries.id).doUpdate { it[Entries.total] = incoming(Entries.total) }.runOn(db))
            assertEquals(changed.copy(total = 3), Entries.where { id eq original.id }.one().runOn(db))
            val inserted = entry("new", "new", 6, "inserted").onConflict(Entries.code)
                .doUpdate { it[Entries.total] = 100L }.returning().one().runOn(db)
            assertEquals(6L, inserted.total)
        }
    }

    @Test
    fun `nullable incoming values and nullable unique targets follow native NULL rules`() = runBlocking {
        database(schemaOf(Entries)) { db ->
            entry("dev", "original", note = "saved").runOn(db)
            val omitted = Entries.insert {
                it[code] = "dev"; it[label] = "unused"; it[total] = 9L
            }.onConflict(Entries.code).doUpdate { it[Entries.note] = incoming(Entries.note) }
            assertNull(omitted.returning(Entries.note).one().runOn(db))
            assertEquals(1L, entry("a", "a").onConflict(Entries.note).doNothing().runOn(db))
            assertEquals(1L, entry("b", "b").onConflict(Entries.note).doNothing().runOn(db))
            assertEquals(1L, entry("c", "c", note = "unique").onConflict(Entries.note).doNothing().runOn(db))
            assertEquals(0L, entry("d", "d", note = "unique").onConflict(Entries.note).doNothing().runOn(db))
            val nullUpdate = entry("dev", "unused").onConflict(Entries.code).doUpdate { it[Entries.note] = null }
            val parameter = db.preview(nullUpdate).parameterSets.single().last()
            assertEquals(Value.Null, parameter.value)
            assertEquals(ValueType(ScalarType.STRING, nullable = true), parameter.type)
            assertEquals(1L, nullUpdate.runOn(db))
        }
    }

    @Test
    fun `conflict handling preserves unrelated unique constraint failures`() = runBlocking {
        database(schemaOf(Entries)) { db ->
            val first = entry("first", "first").returning().one().runOn(db)
            val second = entry("second", "second").returning().one().runOn(db)
            assertFailsWith<ConstraintViolation> {
                entry("new", "first").onConflict(Entries.code).doNothing().runOn(db)
            }
            assertFailsWith<ConstraintViolation> {
                entry("new", "first").onConflict(Entries.code).doUpdate { it[Entries.total] = 9L }.runOn(db)
            }
            assertFailsWith<ConstraintViolation> {
                entry("first", "second").onConflict(Entries.code).doUpdate {
                    it[Entries.label] = incoming(Entries.label)
                }.runOn(db)
            }
            assertEquals(listOf(first, second), Entries.select().orderBy { id.asc() }.runOn(db))
        }
    }

    @Test
    fun `conflict batches report skipped rows and share transaction rollback semantics`() = runBlocking {
        database(schemaOf(Entries)) { db ->
            val original = entry("dev", "dev", 10).returning().one().runOn(db)
            val result = batch(listOf("dev", "new")) { code -> entry(code, code).onConflict(Entries.code).doNothing() }.runOn(db)
            assertEquals(listOf(BatchCount.Known(0), BatchCount.Known(1)), result.counts)
            val updates = batch(listOf("dev", "new", "other")) { code ->
                entry(code, code, 2).onConflict(Entries.code).doUpdate {
                    it[Entries.total] = Entries.total + incoming(Entries.total)
                }
            }.runOn(db)
            assertEquals(List(3) { BatchCount.Known(1) }, updates.counts)
            assertEquals(listOf(12L, 2L, 2L), Entries.select { total }.orderBy { id.asc() }.runOn(db))
            db.transaction { tx ->
                assertNull(entry("dev", "unused").onConflict(Entries.code).doNothing().returning().oneOrNull().runOn(tx))
                assertEquals(12L, Entries.where { code eq "dev" }.select { total }.one().runOn(tx))
            }
            assertFailsWith<IllegalStateException> {
                db.transaction { tx ->
                    entry("dev", "unused").onConflict(Entries.code).doUpdate { it[Entries.total] = 999L }.runOn(tx)
                    entry("rolled-back", "rolled-back").onConflict(Entries.code).doNothing().runOn(tx)
                    error("caller rolled back")
                }
            }
            assertEquals(original.copy(total = 12), Entries.where { code eq "dev" }.one().runOn(db))
            assertNull(Entries.where { code eq "rolled-back" }.oneOrNull().runOn(db))
            assertFailsWith<ConstraintViolation> {
                batch(listOf("atomic-new", "dev")) { code ->
                    entry(code, "collision").onConflict(Entries.code).doUpdate { it[Entries.label] = incoming(Entries.label) }
                }.runOn(db)
            }
            assertNull(Entries.where { code eq "atomic-new" }.oneOrNull().runOn(db))
            assertEquals(original.copy(total = 12), Entries.where { code eq "dev" }.one().runOn(db))
        }
    }

    @Test
    fun `two independent transactions handle the same conflict without losing increments`() = runBlocking {
        concurrentDatabase(schemaOf(Entries)) { db ->
            assertEquals(listOf(0L, 1L), race(db) { tx, writer ->
                entry("dev", "writer-$writer").onConflict(Entries.code).doNothing().runOn(tx)
            }.sorted())
            assertEquals(listOf(1L, 1L), race(db) { tx, writer ->
                entry("dev", "update-$writer").onConflict(Entries.code).doUpdate {
                    it[Entries.total] = Entries.total + 1L
                }.runOn(tx)
            })
            assertEquals(2L, Entries.where { code eq "dev" }.select { total }.one().runOn(db))
            assertEquals(1, Entries.select().runOn(db).size)
        }
    }
}

private suspend fun <T> race(database: Database, block: suspend (Database, Int) -> T): List<T> = withTimeout(15_000) {
    coroutineScope {
        val ready = List(2) { CompletableDeferred<Unit>() }
        val start = CompletableDeferred<Unit>()
        val tasks = ready.mapIndexed { writer, gate -> async {
            database.transaction { tx -> gate.complete(Unit); start.await(); block(tx, writer) }
        } }
        ready.forEach { it.await() }
        start.complete(Unit)
        tasks.awaitAll()
    }
}
