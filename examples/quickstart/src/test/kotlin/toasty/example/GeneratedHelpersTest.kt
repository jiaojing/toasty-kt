package toasty.example

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.Database
import toasty.core.ConstraintViolation
import toasty.core.InvalidTransaction
import toasty.model.*
import toasty.sqlite.SqliteConnector
import kotlin.test.*

class GeneratedHelpersTest {
    @Test
    fun `table helpers use default mappings and DAO transactions without model annotations`() = runBlocking {
        val file = Files.createTempFile("toasty-helpers-", ".db")
        try {
            val schema = schemaOf(Users, Todos)
            val connector = SqliteConnector(file)
            connector.createSchema(schema)
            val database = Database(schema, connector)
            val users = UserDao(database)
            val alice = users.create("Alice", "alice@example.com", true)
            val query: Query<User> = Users.findByEmail(alice.email)
            assertEquals(alice, database.run(query.one()))
            assertFailsWith<ConstraintViolation> {
                database.transaction { tx ->
                    TodoDao(tx).create(alice.id, "rolled back", false)
                    UserDao(tx).create("duplicate", alice.email, true)
                }
            }
            assertEquals(emptyList(), TodoDao(database).forUser(alice.id))
            var expired: UserDao? = null
            database.transaction { tx ->
                expired = UserDao(tx)
                assertEquals(1L, expired.rename(alice.id, "Alice Chen"))
                assertEquals("Alice Chen", expired.find(alice.id)?.name)
                assertFailsWith<InvalidTransaction> { users.find(alice.id) }
            }
            assertFailsWith<InvalidTransaction> { expired!!.find(alice.id) }
            assertEquals("Alice", alice.name)
            assertEquals("Alice Chen", database.run(query.one()).name)
            assertEquals(1L, Users.deleteById(alice.id).runOn(database))
            assertNull(database.run(query.oneOrNull()))
        } finally { Files.deleteIfExists(file) }
    }
}
