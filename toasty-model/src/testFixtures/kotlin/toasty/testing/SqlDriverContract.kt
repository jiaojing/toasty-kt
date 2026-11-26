package toasty.testing

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.Database
import toasty.core.*
import toasty.model.*
import toasty.sql.sql
import kotlin.test.*

private data class Person(val id: Long, val name: String, val active: Boolean, val note: String?)
private object People : Table<Person>("contract_people") {
    val id = long("id", key = true, auto = true)
    val name = string("name", unique = true)
    val active = boolean("active")
    val note = string("note").nullable()
    override fun decode(row: Row<Person>) = Person(row[id], row[name], row[active], row[note])
}
private fun person(name: String) = People.insert { it[People.name] = name; it[active] = true; it[note] = null }
private class PersonDao(private val database: Database) {
    suspend fun create(name: String) = person(name).returning().one().runOn(database)
    suspend fun get(id: Long) = People.where { People.id eq id }.oneOrNull().runOn(database)
}

private data class Metric(val id: Long, val category: String, val amount: Long?, val target: Long, val factor: Double)
private object Metrics : Table<Metric>("contract_metrics") {
    val id = long("id", key = true)
    val category = string("category")
    val amount = long("amount").nullable()
    val target = long("target")
    val factor = double("factor")
    override fun decode(row: Row<Metric>) = Metric(row[id], row[category], row[amount], row[target], row[factor])
}
private fun metric(value: Metric) = Metrics.insert {
    it[id] = value.id; it[category] = value.category; it[amount] = value.amount; it[target] = value.target; it[factor] = value.factor
}
private data class MetricStats(val category: String, val rows: Long, val present: Long, val low: Long?, val high: Long?)

@JvmInline private value class AccountId(val value: Long)
@JvmInline private value class AccountCode(val value: String)
private enum class AccountState { ACTIVE, PAUSED }
private data class ConvertedAccount(val id: AccountId, val code: AccountCode, val state: AccountState, val note: AccountCode?)
private object ConvertedAccounts : Table<ConvertedAccount>("contract_converted_accounts") {
    val id = long("id", key = true, auto = true).transform(encode = AccountId::value, decode = ::AccountId)
    val code = string("code", unique = true).transform(encode = AccountCode::value, decode = ::AccountCode)
    val state = string("state").transform(encode = AccountState::name, decode = AccountState::valueOf)
    val note = string("note").transform(encode = AccountCode::value, decode = ::AccountCode).nullable()
    override fun decode(row: Row<ConvertedAccount>) = ConvertedAccount(row[id], row[code], row[state], row[note])
}
private fun account(code: String, state: AccountState = AccountState.ACTIVE) = ConvertedAccounts.insert {
    it[ConvertedAccounts.code] = AccountCode(code); it[ConvertedAccounts.state] = state; it[note] = null
}
private data class AccountSummary(val id: AccountId, val code: AccountCode)
private val AccountSummaries = mapping<AccountSummary> {
    val id = long("account_id").transform(encode = AccountId::value, decode = ::AccountId)
    val code = string("account_code").transform(encode = AccountCode::value, decode = ::AccountCode)
    columns(id, code).mapTo(::AccountSummary)
}

/** The same application-facing contract runs against every SQL adapter. */
abstract class SqlDriverContract : CompositeKeyContract() {

    @Test
    fun `transformed columns share domain types across predicates writes mappings and SQL codecs`() = runBlocking {
        database(schemaOf(ConvertedAccounts)) { db ->
            val inserted = account("dev").returning().one().runOn(db)
            assertEquals(ConvertedAccount(inserted.id, AccountCode("dev"), AccountState.ACTIVE, null), inserted)
            assertTrue(inserted.id.value > 0)
            val query = ConvertedAccounts.where { (code eq AccountCode("dev")) and (state eq AccountState.ACTIVE) }
            val preview = db.preview(query)
            assertEquals(listOf(Value.Text("dev"), Value.Text("ACTIVE")), preview.parameterSets.single().map { it.value })
            assertEquals(inserted, query.one().runOn(db))
            assertEquals(inserted.id, ConvertedAccounts.where { note.isNull() }.select { id }.one().runOn(db))
            assertEquals(AccountSummary(inserted.id, inserted.code), sql("SELECT code AS account_code, id AS account_id FROM contract_converted_accounts WHERE id = ?")
                .bind(inserted.id, ConvertedAccounts.id.codec).rows(AccountSummaries).one().runOn(db))
            assertEquals(AccountCode("bound"), sql("SELECT ?").bind(AccountCode("bound"), ConvertedAccounts.code.codec)
                .rows(ConvertedAccounts.code.codec).one().runOn(db))
            assertEquals(2, batch(listOf("alpha", "ops")) { account(it) }.runOn(db).counts.size)
            assertEquals(AccountCode("alpha"), ConvertedAccounts.select { code.min() }.one().runOn(db))
            val updated = account("dev", AccountState.PAUSED).onConflict(ConvertedAccounts.code).doUpdate {
                it[ConvertedAccounts.state] = incoming(ConvertedAccounts.state)
                it[ConvertedAccounts.note] = AccountCode("saved")
            }.returning().one().runOn(db)
            assertEquals(inserted.copy(state = AccountState.PAUSED, note = AccountCode("saved")), updated)
            assertEquals(1L, ConvertedAccounts.where { id eq inserted.id }.update { it[note] = null }.runOn(db))
            assertNull(ConvertedAccounts.where { id eq inserted.id }.select { note }.one().runOn(db))
            assertEquals(AccountState.PAUSED, sql("SELECT state FROM contract_converted_accounts WHERE code = ?")
                .bind(inserted.code, ConvertedAccounts.code.codec).rows(ConvertedAccounts.state.codec).one().runOn(db))
            assertEquals(inserted.id, ConvertedAccounts.where { id eq inserted.id }.delete().returning(ConvertedAccounts.id).one().runOn(db))
            assertNull(ConvertedAccounts.where { code eq inserted.code }.oneOrNull().runOn(db))
        }
    }

    @Test
    fun `column conversion failures preserve resource cleanup and explicit transaction rollback`() = runBlocking {
        database(schemaOf(ConvertedAccounts)) { db ->
            val inserted = account("dev").returning().one().runOn(db)
            sql("UPDATE contract_converted_accounts SET state = ? WHERE id = ?")
                .bind("UNKNOWN").bind(inserted.id, ConvertedAccounts.id.codec).runOn(db)
            assertFailsWith<IllegalArgumentException> { ConvertedAccounts.select().one().runOn(db) }
            assertEquals(inserted.code, ConvertedAccounts.select { code }.one().runOn(db))
            ConvertedAccounts.where { id eq inserted.id }.update { it[state] = AccountState.ACTIVE }.runOn(db)
            assertFailsWith<IllegalArgumentException> {
                db.transaction { tx ->
                    ConvertedAccounts.where { id eq inserted.id }.update { it[code] = AccountCode("temporary") }.runOn(tx)
                    sql("UPDATE contract_converted_accounts SET state = ? WHERE id = ?")
                        .bind("UNKNOWN").bind(inserted.id, ConvertedAccounts.id.codec).runOn(tx)
                    ConvertedAccounts.select().one().runOn(tx)
                }
            }
            assertEquals(inserted, ConvertedAccounts.select().one().runOn(db))
        }
    }

    @Test
    fun `aggregates preserve empty sets SQL NULL grouping and DTO mappings`() = runBlocking {
        database(schemaOf(Metrics)) { db ->
            val total = Metrics.count().alias("row_count")
            val present = Metrics.amount.count().alias("present_count")
            val low = Metrics.amount.min().alias("low")
            val high = Metrics.amount.max().alias("high")
            val extrema = Metrics.select(total, present, low, high) { row ->
                listOf(row[total], row[present], row[low], row[high])
            }
            assertEquals(listOf(0L, 0L, null, null), extrema.one().runOn(db))
            val stats = rowMapper(Metrics.category, total, present, low, high) { row ->
                MetricStats(row[Metrics.category], row[total], row[present], row[low], row[high])
            }
            val grouped = Metrics.select(stats).groupBy(Metrics.category).orderBy { category.asc() }
            assertEquals(emptyList(), grouped.runOn(db))
            listOf(Metric(1, "A", 10, 12, 1.5), Metric(2, "A", null, 20, 2.0),
                Metric(3, "A", 30, 25, 3.0), Metric(4, "B", null, 0, 4.0)).forEach { metric(it).runOn(db) }
            assertEquals(listOf(MetricStats("A", 3, 2, 10, 30), MetricStats("B", 1, 0, null, null)), grouped.runOn(db))
            val having = grouped.having { total gt 1L }.having { high gte 20L }
            assertEquals(listOf(MetricStats("A", 3, 2, 10, 30)), having.runOn(db))
            val sqlResult = sql("SELECT category, COUNT(*) AS row_count, COUNT(amount) AS present_count, MIN(amount) AS low, MAX(amount) AS high FROM contract_metrics GROUP BY category ORDER BY category")
                .rows(stats).runOn(db)
            assertEquals(sqlResult, grouped.runOn(db))
            assertEquals(4L, Metrics.select(total).one().runOn(db))
            assertNull(Metrics.where { category eq "B" }.select(low).one().runOn(db))
            assertEquals(30L, Metrics.select { amount.max() }.one().runOn(db))
            assertFailsWith<UnexpectedRecordCount> { grouped.one().runOn(db) }
            assertFailsWith<RecordNotFound> { grouped.having { total gt 99L }.one().runOn(db) }
            val preview = db.preview(having)
            assertEquals(listOf("category", "row_count", "present_count", "low", "high"), preview.resultColumns.map { it.name })
            assertTrue("HAVING ((COUNT(*) > ?) AND (MAX(" in preview.text)
        }
    }

    @Test
    fun `arithmetic projections column comparisons and expression writes keep database semantics`() = runBlocking {
        database(schemaOf(Metrics)) { db ->
            val before = Metric(1, "A", 10, 12, 1.5)
            listOf(before, Metric(2, "A", null, 20, 2.0), Metric(3, "B", 30, 25, 3.0)).forEach { metric(it).runOn(db) }
            val adjusted = (Metrics.amount + Metrics.target * 2L - 1L).alias("adjusted")
            assertEquals(listOf(33L, null, 79L), Metrics.select { adjusted }.orderBy { id.asc() }.runOn(db))
            assertEquals(listOf(null, null, null), Metrics.select { amount + null }.runOn(db))
            assertEquals(listOf(3L), Metrics.where { amount gt target }.select { id }.runOn(db))
            assertEquals(listOf(1L), Metrics.where { target gt amount }.select { id }.runOn(db))
            assertEquals(listOf(1L, 3L), Metrics.where { amount neq target }.select { id }.orderBy { id.asc() }.runOn(db))
            assertEquals(1L, Metrics.where { id eq 1L }.update { it[amount] = amount + target; it[factor] = factor * 2.0 }.runOn(db))
            assertEquals(before.copy(amount = 22, factor = 3.0), Metrics.where { id eq 1L }.one().runOn(db))
            assertEquals(10L, before.amount)
            assertEquals(List(2) { BatchCount.Known(1) }, batch(listOf(1L, 2L)) { key ->
                Metrics.where { id eq key }.update { it[amount] = amount + 1L }
            }.runOn(db).counts)
            assertNull(Metrics.where { id eq 2L }.one().runOn(db).amount)
            assertEquals(23L, Metrics.where { id eq 1L }.one().runOn(db).amount)
            assertFailsWith<IllegalStateException> {
                db.transaction { tx -> Metrics.where { id eq 1L }.update { it[amount] = amount - 3L }.runOn(tx); error("abort") }
            }
            assertEquals(23L, Metrics.where { id eq 1L }.one().runOn(db).amount)
            val twice = (Metrics.target * 2L).alias("twice")
            val aggregate = Metrics.where { id gt 0L }.select { twice.min() }.having { twice.min() gt 1L }.orderBy { twice.min().asc() }.limit(5)
            assertEquals(24L, aggregate.one().runOn(db))
            assertEquals(listOf(2L, 0L, 2L, 1L, 2L, 2L), db.preview(aggregate.one()).parameterSets.single().map { (it.value as Value.Int64).value })
            val writePreview = db.preview(Metrics.where { id eq 1L }.update { it[amount] = amount + 7L; it[category] = "bound" })
            assertEquals(listOf(Value.Int64(7), Value.Text("bound"), Value.Int64(1)), writePreview.parameterSets.single().map { it.value })
        }
    }

    @Test
    fun `offset is independent of limit and cardinality checks apply to the declared page`() = runBlocking {
        database(schemaOf(People)) { db ->
            for (name in listOf("A", "B", "C", "D", "E")) PersonDao(db).create(name)
            val base = People.select { name }.orderBy { name.asc() }
            assertEquals(listOf("C", "D", "E"), base.offset(2).runOn(db))
            assertEquals(listOf("D"), base.offset(3).limit(1).runOn(db))
            val reordered = from(People).limit(1).offset(3).select { name }.orderBy { name.asc() }
            assertEquals(db.preview(base.offset(3).limit(1)).text, db.preview(reordered).text)
            assertEquals(listOf(Value.Int64(1), Value.Int64(3)), db.preview(reordered).parameterSets.single().map { it.value })
            assertEquals(listOf("B"), base.offset(4).offset(1).limit(3).limit(1).runOn(db))
            assertEquals(listOf("C", "D"), from(People).offset(1).limit(2).where { name neq "A" }.select { name }.orderBy { name.asc() }.runOn(db))
            assertEquals(listOf("A", "B", "C", "D", "E"), base.runOn(db))
            assertFailsWith<UnexpectedRecordCount> { base.offset(2).oneOrNull().runOn(db) }
            assertEquals("E", base.offset(4).one().runOn(db))
            assertNull(base.offset(5).oneOrNull().runOn(db))
            assertFailsWith<RecordNotFound> { base.offset(5).one().runOn(db) }
            assertNull(base.offset(1).limit(0).oneOrNull().runOn(db))
            assertEquals(emptyList(), base.offset(Int.MAX_VALUE).runOn(db))
            assertNull(from(People).offset(1).select { count() }.oneOrNull().runOn(db))
            assertEquals(listOf(Value.Int64(2), Value.Int64(2)), db.preview(base.offset(2).limit(9).one()).parameterSets.single().map { it.value })
        }
    }

    @Test
    fun `distinct applies to projected storage rows before paging and mapping and uses selected expressions for sorting`() = runBlocking {
        database(schemaOf(Metrics)) { db ->
            listOf(Metric(1, "A", 10, 1, 1.0), Metric(2, "A", 10, 1, 2.0), Metric(3, "A", null, 1, 3.0),
                Metric(4, "B", 10, 2, 1.0), Metric(5, "B", null, 2, 2.0)).forEach { metric(it).runOn(db) }
            val base = Metrics.select { category }.orderBy { category.asc() }
            val unique = base.distinct().distinct()
            assertEquals(listOf("A", "A", "A", "B", "B"), base.runOn(db))
            assertEquals(listOf("A", "B"), unique.runOn(db))
            assertEquals("B", unique.offset(1).limit(1).one().runOn(db))
            assertFailsWith<UnexpectedRecordCount> { unique.one().runOn(db) }
            assertNull(unique.offset(2).oneOrNull().runOn(db))
            assertEquals(listOf("A", "B"), from(Metrics).distinct().select { category }.orderBy { category.asc() }.runOn(db))
            assertEquals(listOf("same", "same"), Metrics.select { category.map { "same" } }.distinct().runOn(db))
            val mapping = rowMapper(Metrics.category, Metrics.amount) { it[Metrics.category] to it[Metrics.amount] }
            val returned = Metrics.select(mapping).distinct().runOn(db)
            assertEquals(4, returned.size)
            val rows = returned.toSet()
            assertEquals(setOf("A" to 10L, "A" to null, "B" to 10L, "B" to null), rows)
            assertEquals(rows, sql("SELECT DISTINCT category, amount FROM contract_metrics").rows(mapping).runOn(db).toSet())
            assertEquals(setOf(10L, null), Metrics.select { amount }.distinct().runOn(db).toSet())
            assertNull(Metrics.where { amount.isNull() }.select { amount }.distinct().one().runOn(db))
            assertEquals(1L, Metrics.where { amount.isNull() }.select { count() }.groupBy(Metrics.category).distinct().one().runOn(db))
            val shifted = (Metrics.target + 7L).alias("shifted")
            val query = Metrics.where { id gt 0L }.select { shifted }.distinct().orderBy { shifted.desc() }.offset(1).limit(1)
            assertEquals(8L, query.one().runOn(db))
            val preview = db.preview(query)
            assertTrue("ORDER BY 1 DESC" in preview.text)
            assertEquals(listOf(Value.Int64(7), Value.Int64(0), Value.Int64(1), Value.Int64(1)), preview.parameterSets.single().map { it.value })
            val count = Metrics.count().alias("records")
            assertEquals(2L, Metrics.select { count }.groupBy(Metrics.category).having { count gt 1L }
                .distinct().orderBy { count.desc() }.offset(1).limit(1).one().runOn(db))
        }
    }

    @Test
    fun `included parents preserve offsets and distinct child projections keep explicit relation keys`() = runBlocking {
        database(schemaOf(Metrics)) { db ->
            listOf(Metric(1, "parent", null, 0, 1.0), Metric(2, "parent", null, 0, 1.0),
                Metric(11, "child", 10, 1, 1.0), Metric(12, "child", 10, 1, 2.0),
                Metric(13, "child", 20, 1, 1.0), Metric(21, "child", 10, 2, 1.0)).forEach { metric(it).runOn(db) }
            val children = Metrics.where { category eq "child" }
                .select(rowMapper(Metrics.target, Metrics.amount) { it[Metrics.amount] }).distinct()
                .orderBy { target.asc() }.orderBy { amount.asc() }
            val relation = hasMany(Metrics.id, children, Metrics.target)
            val parents = Metrics.where { category eq "parent" }.orderBy { id.asc() }
            val projected = parents.select { category }.offset(1).limit(1).include(relation).one().runOn(db)
            assertEquals(Related("parent", listOf<Long?>(10L)), projected)
            val loaded = parents.select { id }.distinct().include(relation).runOn(db)
            assertEquals(listOf(Related(1L, listOf<Long?>(10L, 20L)), Related(2L, listOf<Long?>(10L))), loaded)
            assertEquals(Related(2L, listOf<Long?>(10L)), parents.select { id }.distinct().offset(1).include(relation).one().runOn(db))
            assertNull(parents.select().offset(2).include(relation).oneOrNull().runOn(db))
        }
    }

    @Test
    fun `table writes share full scalar nullable row and DTO returning without changing their descriptions`() = runBlocking {
        database(schemaOf(People)) { db ->
            val alice = PersonDao(db).create("Alice")
            val bob = PersonDao(db).create("Bob")
            val target = People.where { id eq alice.id }
            val write = target.update { it[name] = "Alice Chen"; it[note] = null }
            val returned = write.returning()
            val counted: Command<Long> = write
            assertEquals(alice, target.one().runOn(db))
            assertEquals(alice.copy(name = "Alice Chen"), returned.one().runOn(db))
            assertEquals(1L, counted.runOn(db))
            assertEquals("Alice", alice.name)
            assertNull(target.update { it[note] = null }.returning(People.note).one().runOn(db))
            val row = target.update { it[note] = "ready" }.returning(People.id, People.note).one().runOn(db)
            assertEquals(alice.id, row[People.id])
            assertEquals("ready", row[People.note])
            val labels = rowMapper(People.id, People.name) { it[People.id] to it[People.name] }
            assertEquals(bob.id to "Bobby", People.where { id eq bob.id }.update { it[name] = "Bobby" }.returning(labels).one().runOn(db))
            val missing = People.where { id eq -1L }
            assertEquals(emptyList(), missing.update { it[note] = null }.returning().runOn(db))
            assertFailsWith<RecordNotFound> { missing.update { it[note] = null }.returning(People.note).one().runOn(db) }
            assertEquals(alice.copy(name = "Alice Chen", note = "ready"), target.delete().returning().one().runOn(db))
            assertEquals(bob.id to "Bobby", People.where { id eq bob.id }.delete().returning(labels).one().runOn(db))
            assertNull(target.delete().returning(People.id).oneOrNull().runOn(db))
            assertEquals(emptyList(), missing.delete().returning().runOn(db))
            assertFailsWith<RecordNotFound> { missing.delete().returning().one().runOn(db) }
            assertEquals(0L, missing.delete().runOn(db))
        }
    }

    @Test
    fun `returning cardinality checks keep the full write scope and explicit transactions roll it back`() = runBlocking {
        database(schemaOf(People)) { db ->
            listOf("Alice", "Bob").forEach { PersonDao(db).create(it) }
            val target = People.where { active eq true }
            assertFailsWith<UnexpectedRecordCount> {
                target.update { it[note] = "committed" }.returning(People.id).one().runOn(db)
            }
            assertEquals(listOf("committed", "committed"), target.select { note }.runOn(db))
            assertFailsWith<UnexpectedRecordCount> {
                db.transaction { tx -> target.update { it[note] = "rollback" }.returning().oneOrNull().runOn(tx) }
            }
            assertEquals(listOf("committed", "committed"), target.select { note }.runOn(db))
            assertFailsWith<UnexpectedRecordCount> {
                db.transaction { tx -> target.delete().returning(People.id).one().runOn(tx) }
            }
            assertEquals(2L, target.select { count() }.one().runOn(db))
            assertFailsWith<UnexpectedRecordCount> { target.delete().returning().one().runOn(db) }
            assertEquals(emptyList(), target.runOn(db))
        }
    }

    @Test
    fun `target branches are independent and reading clauses configure SQL rather than sequential row transforms`() = runBlocking {
        database(schemaOf(People)) { db ->
            val first = PersonDao(db).create("first")
            PersonDao(db).create("second")
            PersonDao(db).create("third")
            People.where { id eq first.id }.update { it[active] = false }.runOn(db)
            val target = People.where { active eq true }
            val canonical = target.select { name }.orderBy { id.asc() }.limit(1)
            val reordered = from(People).limit(1).orderBy { id.asc() }.select { name }.where { active eq true }
            assertEquals(db.preview(canonical).text, db.preview(reordered).text)
            assertEquals(db.preview(canonical).parameterSets, db.preview(reordered).parameterSets)
            assertEquals(listOf("second"), reordered.runOn(db))
            val second = target.where { name eq "second" }
            val mutation = second.update { it[note] = "branch" }
            assertEquals(1L, mutation.runOn(db))
            assertEquals(2L, target.select { count() }.one().runOn(db))
            assertEquals(1L, second.delete().runOn(db))
            assertEquals(listOf("third"), target.select { name }.runOn(db))
        }
    }

    @Test
    fun `single table predicates preserve bounds grouping and SQL NULL semantics for reads and writes`() = runBlocking {
        database(schemaOf(People)) { db ->
            val people = listOf("Alice", "Bob", "Carol", "Dana").map { PersonDao(db).create(it) }
            val bob = people[1].id
            val carol = people[2].id
            val dana = people[3].id
            People.where { id eq bob }.update { it[note] = "ready" }.runOn(db)
            People.where { id eq carol }.update { it[note] = "pending" }.runOn(db)
            People.where { id eq dana }.update { it[active] = false }.runOn(db)
            suspend fun names(predicate: People.() -> Predicate<Person>) =
                People.where(predicate).select { name }.orderBy { id.asc() }.runOn(db)
            assertEquals(listOf("Bob", "Carol"), names { id.between(bob, carol) })
            assertEquals(listOf("Dana"), names { id gt carol })
            assertEquals(listOf("Alice", "Bob"), names { id lte bob })
            assertEquals(listOf("Alice", "Bob", "Carol"), names { ((id gte bob) and (id lt dana)) or (name eq "Alice") })
            assertEquals(listOf("Bob", "Carol", "Dana"), names { name neq "Alice" })
            assertEquals(listOf("Carol", "Dana"), names { name.notInList(listOf("Alice", "Bob")) })
            assertEquals(listOf("Alice", "Dana"), names { !(active eq true) or (name eq "Alice") })
            assertEquals(listOf("Alice", "Dana"), names { note.isNull() })
            assertEquals(listOf("Bob", "Carol"), names { note neq null })
            assertEquals(listOf("Carol"), names { note neq "ready" })
            assertEquals(emptyList(), names { note.notInList(listOf("ready", null)) })
            assertEquals(listOf("Alice", "Bob", "Carol", "Dana"), names { note.notInList(emptyList()) })
            assertEquals(2L, People.where { (id gte bob) and !(name eq "Dana") }.update { it[note] = "done" }.runOn(db))
            assertEquals(listOf("Bob", "Carol"), names { note.isNotNull() and (note eq "done") })
            assertEquals(1L, People.where { (id gt carol) or (name eq "missing") }.delete().runOn(db))
            assertEquals(listOf("Alice", "Bob", "Carol"), names { id lte dana })
        }
    }

    @Test
    fun `LIKE binds patterns and explicit escape characters and supports nullable text`() = runBlocking {
        database(schemaOf(People)) { db ->
            val payload = "A_100%'; DELETE FROM contract_people; --"
            for (name in listOf("Alice", "A_200%", payload)) PersonDao(db).create(name)
            People.where { name eq payload }.update { it[note] = "ready_100%" }.runOn(db)
            val escaped = People.where { name.like("A\\_%") }.select { name }.orderBy { id.asc() }
            assertEquals(listOf("A_200%", payload), escaped.runOn(db))
            assertEquals(listOf("A_200%", payload), People.where { name.like("A!_%", escape = '!') }.select { name }.orderBy { id.asc() }.runOn(db))
            assertEquals(listOf("Alice"), People.where { !name.like("A\\_%") }.select { name }.runOn(db))
            assertEquals(payload, People.where { note.like("ready\\_100\\%") }.select { name }.one().runOn(db))
            val query = People.where { (name eq payload) or note.like("ready!_100!%", escape = '!') }
            val preview = db.preview(query)
            assertFalse(payload in preview.text)
            assertEquals(listOf(Value.Text(payload), Value.Text("ready!_100!%"), Value.Text("!")), preview.parameterSets.single().map { it.value })
            assertEquals(payload, query.one().runOn(db).name)
        }
    }

    @Test
    fun `DAO CRUD default mapping and generated identities are backend independent`() = runBlocking {
        database(schemaOf(People)) { db ->
            val dao = PersonDao(db)
            val alice = dao.create("Alice")
            assertTrue(alice.id > 0)
            assertEquals(alice, dao.get(alice.id))
            assertEquals(1L, People.where { id eq alice.id }.update { it[name] = "Alice Chen"; it[note] = "ready" }.runOn(db))
            assertEquals(Person(alice.id, "Alice Chen", true, "ready"), dao.get(alice.id))
            assertEquals("Alice", alice.name)
            assertEquals(1L, People.where { id eq alice.id }.delete().runOn(db))
            assertNull(dao.get(alice.id))
        }
    }

    @Test
    fun `raw SQL bindings labels scalar results and strict cardinality share the same path`() = runBlocking {
        database(schemaOf(People)) { db ->
            val payload = "Alice'; DELETE FROM contract_people; --"
            val alice = PersonDao(db).create(payload)
            assertEquals(alice, sql("SELECT note, active, name, id FROM contract_people WHERE name = ?")
                .bind(payload).rows(People).one().runOn(db))
            assertEquals(1L, sql("SELECT COUNT(*) FROM contract_people").rows(LongCodec).one().runOn(db))
            assertNull(sql("SELECT note FROM contract_people WHERE id = ?").bind(alice.id).rows(StringCodec.nullable()).one().runOn(db))
            PersonDao(db).create("Bob")
            assertFailsWith<UnexpectedRecordCount> { People.select().one().runOn(db) }
            assertFailsWith<InvalidResult> { sql("SELECT name AS other FROM contract_people WHERE 1 = 0").rows(People).runOn(db) }
        }
    }

    @Test
    fun `SQL preview and returning do not alter query cardinality or write scope`() = runBlocking {
        database(schemaOf(People)) { db ->
            val query = People.where { name eq "Alice" }.limit(10).oneOrNull()
            val preview = db.preview(query)
            assertEquals(listOf(Value.Text("Alice"), Value.Int64(2)), preview.parameterSets.single().map { it.value })
            assertEquals(0L, sql("SELECT COUNT(*) FROM contract_people").rows(LongCodec).one().runOn(db))
            PersonDao(db).create("Alice")
            assertEquals("Alice", query.runOn(db)?.name)
            val raw = "UPDATE contract_people SET note = ? RETURNING id"
            assertEquals(raw, db.preview(sql(raw).bind("ready").rows(LongCodec).one()).text)
            assertTrue(sql(raw).bind("ready").rows(LongCodec).one().runOn(db) > 0)
        }
    }

    @Test
    fun `batch counts and rollback only transactions preserve atomicity`() = runBlocking {
        database(schemaOf(People)) { db ->
            assertEquals(List(2) { BatchCount.Known(1) }, batch(listOf("Alice", "Bob")) { person(it) }.runOn(db).counts)
            assertFailsWith<InvalidTransaction> {
                db.transaction { tx ->
                    PersonDao(tx).create("before failed batch")
                    assertFailsWith<ConstraintViolation> { batch(listOf("duplicate", "duplicate")) { person(it) }.runOn(tx) }
                }
            }
            assertEquals(listOf("Alice", "Bob"), People.select { name }.orderBy { id.asc() }.runOn(db))
        }
    }

    @Test
    fun `transaction handles commit roll back and reject parent or expired use`() = runBlocking {
        database(schemaOf(People)) { db ->
            var expired: Database? = null
            assertFailsWith<IllegalStateException> {
                db.transaction { tx ->
                    expired = tx
                    val alice = PersonDao(tx).create("rolled back")
                    assertEquals("rolled back", PersonDao(tx).get(alice.id)?.name)
                    assertFailsWith<InvalidTransaction> { PersonDao(db).get(alice.id) }
                    error("abort")
                }
            }
            assertFailsWith<InvalidTransaction> { People.select().runOn(expired!!) }
            assertEquals(emptyList(), People.select().runOn(db))
            db.transaction { tx -> PersonDao(tx).create("committed") }
            assertEquals("committed", People.select { name }.one().runOn(db))
        }
    }

    @Test(timeout = 15_000)
    fun `actual coroutine cancellation rolls back and releases the transaction connection`() = runBlocking {
        database(schemaOf(People)) { db ->
            coroutineScope {
                val entered = CompletableDeferred<Unit>()
                val job = launch {
                    db.transaction { tx ->
                        PersonDao(tx).create("cancelled")
                        entered.complete(Unit)
                        awaitCancellation()
                    }
                }
                entered.await()
                job.cancelAndJoin()
            }
            assertEquals(emptyList(), People.select().runOn(db))
            assertFailsWith<CancellationException> { db.transaction { throw CancellationException("caller cancellation") } }
            assertEquals("after cancellation", PersonDao(db).create("after cancellation").name)
        }
    }
}
