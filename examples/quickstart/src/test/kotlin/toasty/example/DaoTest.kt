package toasty.example

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.Database
import toasty.core.InvalidTransaction
import toasty.model.schemaOf
import toasty.sqlite.SqliteConnector
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class DaoTest {
    @Test
    fun `ordinary DAO combines table writes with SQL projections and aggregate mappings`() = runBlocking {
        val file = Files.createTempFile("toasty-dao-", ".db")
        try {
            val connector = SqliteConnector(file)
            val schema = schemaOf(Users, Todos)
            connector.createSchema(schema)
            val database = Database(schema, connector)
            val users = UserDao(database)
            val alice = users.create(name = "Alice", email = "alice@example.com", enabled = true)
            val bob = users.create(name = "Bob", email = "bob@example.com", enabled = true)
            TodoDao(database).create(userId = alice.id, title = "Toasty", done = false)
            TodoDao(database).create(userId = alice.id, title = "Docs", done = false, note = "ready")

            // SQL-only reads need no registered Table definitions.
            val reads = UserDao(Database(connector))
            assertEquals(UserSummary(alice.id, "Alice"), reads.summary(alice.id))
            assertNull(reads.summary(999))
            assertEquals(listOf(UserStats(alice.id, "Alice", 2), UserStats(bob.id, "Bob", 0)), reads.stats(true))
            assertEquals(emptyList(), reads.stats(false))
            assertEquals(1L, users.rename(alice.id, "Alice Chen"))
            assertEquals(UserSummary(alice.id, "Alice Chen"), reads.summary(alice.id))
            assertEquals(alice.copy(name = "Alice Chen"), users.renameAndGet(alice.id, "Alice Chen"))
            assertNull(users.renameAndGet(999, "missing"))
            val todos = TodoDao(database)
            todos.create(userId = bob.id, title = "Second user", done = false)
            assertEquals(listOf(alice.id), todos.pendingUserIds(offset = 0, limit = 1))
            assertEquals(listOf(bob.id), todos.pendingUserIds(offset = 1, limit = 1))
            assertEquals(emptyList(), todos.pendingUserIds(offset = 2, limit = 1))
            val carol = users.getOrAdd("Carol", "carol@example.com", enabled = true)
            assertEquals(carol, users.getOrAdd("unused", "carol@example.com", enabled = false))
            assertEquals(carol.copy(name = "Carol Chen", enabled = false),
                users.upsert("Carol Chen", "carol@example.com", enabled = false))
            assertEquals("new@example.com", users.upsert("New", "new@example.com", enabled = true).email)
        } finally { Files.deleteIfExists(file) }
    }

    @Test
    fun `table writes and SQL reads share the supplied DAO transaction and roll back on failure`() = runBlocking {
        val file = Files.createTempFile("toasty-dao-tx-", ".db")
        try {
            val connector = SqliteConnector(file)
            val schema = schemaOf(Users, Todos)
            connector.createSchema(schema)
            val database = Database(schema, connector)
            val users = UserDao(database)
            val alice = users.create(name = "Alice", email = "alice@example.com", enabled = true)
            var expired: UserDao? = null
            assertFailsWith<IllegalStateException> {
                database.transaction { tx ->
                    val scoped = UserDao(tx)
                    expired = scoped
                    scoped.rename(alice.id, "temporary")
                    assertEquals(UserSummary(alice.id, "temporary"), scoped.summary(alice.id))
                    assertFailsWith<InvalidTransaction> { users.summary(alice.id) }
                    error("caller failed")
                }
            }
            assertFailsWith<InvalidTransaction> { expired!!.summary(alice.id) }
            assertEquals(UserSummary(alice.id, "Alice"), users.summary(alice.id))
            database.transaction { tx -> UserDao(tx).rename(alice.id, "Alice Chen") }
            assertEquals(UserSummary(alice.id, "Alice Chen"), users.summary(alice.id))
        } finally { Files.deleteIfExists(file) }
    }
}
