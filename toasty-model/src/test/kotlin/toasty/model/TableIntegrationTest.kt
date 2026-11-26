package toasty.model

import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.Database
import toasty.core.*
import toasty.runtime.Executor
import toasty.sql.sql
import toasty.sqlite.SqliteConnector
import kotlin.test.*

@JvmInline private value class PersonId(val value: Long)
@JvmInline private value class Email(val value: String) {
    init { require('@' in value) { "Expected an email address" } }
}
private val personIds = LongCodec.transform(encode = PersonId::value, decode = ::PersonId)
private val emails = StringCodec.transform(encode = Email::value, decode = ::Email)
private data class Person(val id: PersonId, val name: String, val email: Email?, val active: Boolean)
private data class PersonContact(val id: PersonId, val email: Email?)
private data class Event(val message: String, val tag: String?)

private object People : Table<Person>("people") {
    val id = column("id", personIds, key = true, auto = true)
    val name = string("display_name")
    val email = column("email", emails, unique = true).nullable()
    val active = boolean("active")
    var decodeCalls = 0
    var decoding: (() -> Unit)? = null
    override fun decode(row: Row<Person>): Person {
        decodeCalls++
        decoding?.invoke()
        return Person(row[id], row[name], row[email], row[active])
    }
}
private object Events : Table<Event>("events") {
    val message = string("message")
    val tag = string("tag").nullable()
    override fun decode(row: Row<Event>) = Event(row[message], row[tag])
}
private fun insertPerson(name: String, email: Email? = null) = People.insert {
    it[People.name] = name; it[People.email] = email; it[active] = true
}
private class PersonDao(private val database: Database) {
    suspend fun find(id: PersonId): Person? = People.where { People.id eq id }.oneOrNull().runOn(database)
    suspend fun rename(id: PersonId, name: String): Long =
        from(People).where { People.id eq id }.update { it[People.name] = name }.runOn(database)
}

class TableIntegrationTest {
    @Test
    fun `conflict expressions retain domain codecs and reject foreign layouts or escaped incoming before I O`() = runBlocking {
        database { db, observed, _ ->
            val alice = insertPerson("Alice", Email("alice@example.com")).onConflict(People.email).doUpdate {
                it[People.name] = incoming(People.name)
            }.returning().one().runOn(db)
            val updated = insertPerson("Alice Chen", Email("alice@example.com")).onConflict(People.email).doUpdate {
                it[People.email] = incoming(People.email)
                it[People.name] = incoming(People.name)
            }.returning().one().runOn(db)
            assertEquals(alice.copy(name = "Alice Chen"), updated)
            val foreign = object : Table<Person>("other_people") {
                val name = string("name", unique = true)
                override fun decode(row: Row<Person>): Person = error("not used")
            }
            val opens = observed.opened
            assertFailsWith<InvalidStatement> { insertPerson("unused").onConflict(foreign.name) }
            assertFailsWith<InvalidStatement> {
                insertPerson("unused").onConflict(People.email).doUpdate { it[People.name] = incoming(foreign.name) }
            }
            assertFailsWith<InvalidStatement> { insertPerson("unused").onConflict(People.name).doNothing().runOn(db) }
            assertFailsWith<InvalidStatement> { insertPerson("unused").onConflict(People.email).doUpdate { }.runOn(db) }
            lateinit var escaped: Expression<Person, String>
            insertPerson("unused").onConflict(People.email).doUpdate { escaped = incoming(People.name); it[People.name] = escaped }
            assertFailsWith<InvalidStatement> { People.select { escaped }.runOn(db) }
            assertFailsWith<InvalidStatement> { People.where { id eq alice.id }.update { it[name] = escaped }.runOn(db) }
            assertEquals(opens, observed.opened)
        }
    }

    private class Observed(private val inner: Connector) : Connector by inner {
        override val capabilities = inner.capabilities
        val operations = mutableListOf<Operation>()
        var opened = 0
        var closed = 0
        override suspend fun connect(): Connection {
            val connection = inner.connect()
            opened++
            return object : Connection {
                override suspend fun execute(schema: DbSchema, operation: Operation): ExecResponse {
                    operations += operation
                    return connection.execute(schema, operation)
                }
                override suspend fun close() { try { connection.close() } finally { closed++ } }
            }
        }
    }
    private suspend fun database(block: suspend (Database, Observed, SqliteConnector) -> Unit) {
        val file = Files.createTempFile("toasty-table-", ".db")
        try {
            val sqlite = SqliteConnector(file)
            val schema = schemaOf(People, Events)
            sqlite.createSchema(schema)
            val observed = Observed(sqlite)
            block(Database(schema, observed), observed, sqlite)
            assertEquals(observed.opened, observed.closed)
        } finally {
            People.decoding = null
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun `default table mapping and codec snapshots work through a DAO`() = runBlocking {
        database { db, _, _ ->
            val alice = insertPerson("Alice", Email("alice@example.com")).returning().one().runOn(db)
            val dao = PersonDao(db)
            assertEquals(alice, dao.find(alice.id))
            assertEquals(1L, dao.rename(alice.id, "Alice Chen"))
            assertEquals("Alice", alice.name)
            assertEquals("Alice Chen", dao.find(alice.id)?.name)
            People.where { id eq alice.id }.update { it[email] = null }.runOn(db)
            assertNull(dao.find(alice.id)?.email)
            assertEquals(1L, People.where { id eq alice.id }.delete().runOn(db))
            assertNull(dao.find(alice.id))
        }
    }

    @Test
    fun `source and table shorthand construct equivalent independent reusable queries`() = runBlocking {
        database { db, observed, sqlite ->
            val query: Query<Person> = from(People).select().where { active eq true }
            val exact: Command<Person> = query.one()
            val optional: Command<Person?> = query.oneOrNull()
            val short: Query<Person> = People.select().where { active eq true }
            assertEquals(0, observed.opened)
            assertEquals(emptyList(), db.run(query))
            val alice = insertPerson("Alice").returning().one().runOn(db)
            assertEquals(listOf(alice), db.run(query))
            assertEquals(alice, db.run(exact))
            assertEquals(alice, db.run(optional))
            assertEquals(db.run(query), short.runOn(db))
            val alternate = Database(schemaOf(People, Events), sqlite)
            assertEquals(alice, query.one().runOn(alternate))
            val base = from(People)
            val absent = base.where { name eq "missing" }.select()
            assertNull(absent.oneOrNull().runOn(db))
            assertEquals(alice, base.select().one().runOn(db))
        }
    }

    @Test
    fun `projected queries retain SQL construction but mapping after fetch is ordinary Kotlin`() = runBlocking {
        database { db, observed, _ ->
            insertPerson("Zed").runOn(db)
            insertPerson("Alice").runOn(db)
            val query = from(People).select { name }.where { active eq true }.orderBy { name.asc() }.limit(1)
            assertEquals(listOf("ALICE"), query.runOn(db).map { it.uppercase() })
            val statement = (observed.operations.last() as Operation.QuerySql).statement as Statement.Select
            assertEquals(listOf(People.name.column), statement.projection.map { (it.expression as Expr.Column).id })
            assertEquals(1, statement.limit)
            val labels = columns(People.id, People.name) { it[People.id] to it[People.name] }
            val label = People.select(labels).orderBy { name.asc() }.limit(1).one().runOn(db)
            assertEquals("Alice", label.second)

            val contacts = People.select(People.id, People.email) { row ->
                PersonContact(id = row[People.id], email = row[People.email])
            }.where { name eq "Alice" }
            assertEquals(PersonContact(label.first, null), contacts.one().runOn(db))
            val contactSelect = (observed.operations.last() as Operation.QuerySql).statement as Statement.Select
            assertEquals(
                listOf(People.id.column, People.email.column),
                contactSelect.projection.map { (it.expression as Expr.Column).id },
            )

            val sqlLabel = sql("SELECT display_name, id FROM people WHERE id = ?")
                .bind(label.first, personIds)
                .rows(columns(People.id, People.name).mapTo(::Pair))
                .one().runOn(db)
            assertEquals(label, sqlLabel)
        }
    }

    @Test
    fun `cardinality precedes constructors and NULL remains one record`() = runBlocking {
        database { db, _, _ ->
            insertPerson("Alice").runOn(db)
            insertPerson("Bob").runOn(db)
            val before = People.decodeCalls
            assertFailsWith<UnexpectedRecordCount> { People.select().one().runOn(db) }
            assertFailsWith<UnexpectedRecordCount> { People.select().oneOrNull().runOn(db) }
            assertFailsWith<RecordNotFound> { People.where { name eq "missing" }.one().runOn(db) }
            assertEquals(before, People.decodeCalls)
            val first: List<Person> = People.select().orderBy { id.asc() }.limit(1).runOn(db)
            assertEquals(1, first.size)
            assertEquals(first.single(), People.select().orderBy { id.asc() }.limit(1).one().runOn(db))
            assertNull(People.select { email }.limit(1).one().runOn(db))
            assertNull(People.select().limit(0).oneOrNull().runOn(db))
        }
    }

    @Test
    fun `tables without primary keys still decode ordinary objects`() = runBlocking {
        database { db, _, _ ->
            insertInto(Events) { it[message] = "created" }.runOn(db)
            assertEquals(Event("created", null), Events.select().one().runOn(db))
            val tagQuery: Query<String?> = Events.select(Events.tag)
            assertNull(tagQuery.one().runOn(db))
            Events.where { message eq "created" }.update { it[tag] = "audit" }.runOn(db)
            assertEquals("audit", tagQuery.one().runOn(db))
            val messageQuery: Query<String> = from(Events).select(Events.message)
            assertEquals("created", messageQuery.one().runOn(db))
            val row = Events.select(Events.message) { it }
            assertEquals("created", row.one().runOn(db)[Events.message])
        }
    }

    @Test
    fun `table definitions freeze before use and domain decoding failures remain explicit`() = runBlocking {
        class Editable : Table<String>("editable") {
            val text = string("text")
            fun late() = string("late")
            override fun decode(row: Row<String>) = row[text]
        }
        val defined = Editable()
        defined.definition
        assertFailsWith<InvalidSchema> { defined.late() }
        val queried = Editable()
        from(queried).select()
        assertFailsWith<InvalidSchema> { queried.late() }
        assertFailsWith<InvalidSchema> { schemaOf(defined, queried) }
        database { db, observed, _ ->
            insertPerson("Alice").runOn(db)
            toasty.sql.sql("UPDATE people SET email = 'invalid'").runOn(db)
            assertFailsWith<IllegalArgumentException> { People.select().one().runOn(db) }
            assertEquals(observed.opened, observed.closed)
        }
    }

    @Test
    fun `projection width roots missing values and bounded writes fail before IO`() = runBlocking {
        database { db, observed, _ ->
            assertFailsWith<InvalidStatement> { from(People).limit(1).where { active eq true }.delete() }
            assertFailsWith<InvalidStatement> { from(People).offset(0).where { active eq true }.delete() }
            assertFailsWith<InvalidStatement> { from(People).offset(-1) }
            assertFailsWith<InvalidStatement> { People.select().offset(-1) }
            assertFailsWith<InvalidStatement> { from(People).distinct().where { active eq true }.update { it[name] = "wrong" } }
            assertFailsWith<InvalidStatement> { db.preview(People.select { name }.distinct().orderBy { id.asc() }) }
            assertFailsWith<InvalidStatement> { from(People).orderBy { id.asc() }.where { active eq true }.update { it[name] = "wrong" } }
            assertFailsWith<InvalidStatement> { insertInto(People) { it[active] = true }.runOn(db) }
            assertFailsWith<InvalidStatement> { People.insert { }.runOn(db) }
            assertEquals(0, observed.opened)
            insertPerson("Alice").runOn(db)
            assertFailsWith<InvalidResult> {
                People.select(rowMapper(People.id) { it[People.name] }).one().runOn(db)
            }
            val other = object : Table<Person>("different_people") {
                val id = column("id", personIds)
                override fun decode(row: Row<Person>) = error("unused")
            }
            assertFailsWith<InvalidStatement> { from(People).where { other.id eq PersonId(1) } }
            assertFailsWith<InvalidStatement> { People.select(other.id) }
        }
    }

    @Test
    fun `RETURNING runs once and cardinality never reduces the write scope`() = runBlocking {
        database { db, observed, _ ->
            val alice = insertPerson("Alice").returning().one().runOn(db)
            insertPerson("Bob").runOn(db)
            insertPerson("Carol").runOn(db)
            val before = observed.operations.size
            assertFailsWith<UnexpectedRecordCount> {
                People.where { id gt alice.id }.update { it[name] = "changed" }.returning(People.id).one().runOn(db)
            }
            assertEquals(before + 1, observed.operations.size)
            assertEquals(listOf("Alice", "changed", "changed"), People.select { name }.orderBy { id.asc() }.runOn(db))
        }
    }

    @Test
    fun `mapping runs after owned connection closes and failures roll back in explicit transactions`() = runBlocking {
        database { db, observed, _ ->
            val alice = insertPerson("Alice").returning().one().runOn(db)
            People.decoding = { assertEquals(observed.opened, observed.closed) }
            assertEquals(alice, People.select().one().runOn(db))
            assertEquals(alice, People.where { id eq alice.id }.update { it[name] = "Alice" }.returning().one().runOn(db))
            People.decoding = null
            for (failure in listOf(IllegalStateException("mapping failed"), CancellationException("mapping cancelled"))) {
                val thrown = assertFailsWith<Exception> {
                    db.transaction { tx ->
                        People.decoding = { throw failure }
                        People.where { id eq alice.id }.update { it[name] = "temporary" }.returning().one().runOn(tx)
                    }
                }
                People.decoding = null
                assertEquals(failure.message, thrown.message)
                assertEquals(failure::class, thrown::class)
                assertEquals("Alice", PersonDao(db).find(alice.id)?.name)
            }
        }
    }

    @Test
    fun `returning preview capability and projection checks are pure and only ordinary writes enter batches`() = runBlocking {
        database { db, observed, _ ->
            val target = People.where { active eq true }
            val update = target.update { it[email] = null; it[name] = "new" }
            val delete = target.delete()
            val before = People.decodeCalls
            val preview = db.preview(update.returning().one())
            assertEquals(listOf("id", "display_name", "email", "active"), preview.resultColumns.map { it.name })
            assertEquals(listOf(Value.Null, Value.Text("new"), Value.Bool(true)), preview.parameterSets.single().map { it.value })
            assertEquals(emails.type.copy(nullable = true), preview.parameterSets.single().first().type)
            assertTrue("RETURNING" in preview.text && "LIMIT" !in preview.text)
            assertTrue("RETURNING" in db.preview(delete.returning(People.name).oneOrNull()).text)
            assertTrue(db.preview(update).resultColumns.isEmpty())
            assertTrue(db.preview(delete).resultColumns.isEmpty())
            val unsupported = object : Connector by observed {
                override val capabilities = observed.capabilities.copy(updateReturning = false, deleteReturning = false)
            }
            val limited = Database(schemaOf(People, Events), unsupported)
            assertFailsWith<UnsupportedFeature> { limited.preview(update.returning()) }
            assertFailsWith<UnsupportedFeature> { update.returning().runOn(limited) }
            assertFailsWith<UnsupportedFeature> { delete.returning().runOn(limited) }
            assertFailsWith<UnsupportedFeature> {
                batch(listOf(1)) { delete.returning(People.id.map { it.value }).one() }.runOn(db)
            }
            assertFailsWith<InvalidStatement> { update.returning(People.id.count()) }
            assertFailsWith<InvalidStatement> { delete.returning(People.name.alias("label")) }
            val other = object : Table<Person>("other_people") {
                val id = column("id", personIds)
                override fun decode(row: Row<Person>) = error("unused")
            }
            assertFailsWith<InvalidStatement> { delete.returning(other.id) }
            assertEquals(before, People.decodeCalls)
            assertEquals(0, observed.opened)
            assertEquals(0L, update.runOn(limited))
            assertEquals(listOf(BatchCount.Known(0)), batch(listOf(1)) { delete }.runOn(db).counts)
        }
    }

    @Test
    fun `transaction-scoped Database works with the same DAO type and rejects expired parent and nested use`() = runBlocking {
        database { db, _, _ ->
            val alice = insertPerson("Alice").returning().one().runOn(db)
            var expired: PersonDao? = null
            assertFailsWith<IllegalStateException> {
                db.transaction { tx ->
                    val dao = PersonDao(tx)
                    expired = dao
                    dao.rename(alice.id, "temporary")
                    assertEquals("temporary", dao.find(alice.id)?.name)
                    assertFailsWith<InvalidTransaction> { PersonDao(db).find(alice.id) }
                    assertFailsWith<InvalidTransaction> { tx.transaction { } }
                    error("caller failed")
                }
            }
            assertFailsWith<InvalidTransaction> { expired!!.find(alice.id) }
            assertEquals("Alice", PersonDao(db).find(alice.id)?.name)
        }
    }

    @Test
    fun `registered schema and custom executor result shape are verified before decoding`() = runBlocking {
        database { db, _, sqlite ->
            insertPerson("Alice").runOn(db)
            assertFailsWith<InvalidStatement> { People.select().one().runOn(Database(DbSchema(emptyList()), sqlite)) }
            val mismatched = DbSchema(listOf(TableDef(People.definition.id, People.definition.columns.dropLast(1))))
            assertFailsWith<InvalidSchema> { People.select().one().runOn(Database(mismatched, sqlite)) }
            var called = false
            val projection = rowMapper(People.name) { called = true; it[People.name] }
            val executor = object : Executor {
                override val schema = schemaOf(People, Events)
                override suspend fun execute(statement: Statement): ExecResponse =
                    ExecResponse.Rows(RowShape(listOf(LongCodec.type)), listOf(listOf(Value.Int64(1))))
            }
            assertFailsWith<InvalidResult> { People.select(projection).one().runOn(Database(executor)) }
            assertEquals(false, called)
        }
    }
}
