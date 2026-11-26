package toasty.example

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import toasty.Database
import toasty.model.*
import toasty.sqlite.SqliteConnector
import toasty.runtime.SqlEvent
import toasty.runtime.observed

fun main() = runBlocking {
    val path = Files.createTempFile("toasty-quickstart-", ".db")
    try {
        val schema = schemaOf(Users, Todos)
        val connector = SqliteConnector(path)
        connector.createSchema(schema)
        // Observation is optional. It receives SQL metadata after each execution.
        val events = mutableListOf<SqlEvent>()
        val database = Database(schema, connector.observed(events::add))

        // Pass tx to each DAO to keep all writes on the same transaction.
        val alice = database.transaction { tx ->
            val user = UserDao(tx).create(name = "Alice", email = "alice@example.com", enabled = true)
            val inserted = TodoDao(tx).createAll(user.id, listOf(
                NewTodo("Try the table DSL"), NewTodo("Read the SQL guide", done = true),
            ))
            check(inserted.counts.size == 2)
            user
        }
        println("Created: $alice")

        val users = UserDao(database)
        val todos = TodoDao(database)

        // KSP generates this extension from @FindBy on Users.email.
        check(Users.findByEmail("alice@example.com").one().runOn(database) == alice)
        val renamed = users.renameAndGet(alice.id, "Alice Chen")
        check(renamed == alice.copy(name = "Alice Chen"))

        // Constructing and previewing a query does not open a connection.
        val pending = from(Todos).select().where { done eq false }.orderBy { id.asc() }
        println("Pending SQL: ${database.preview(pending).text}")
        check(todos.pendingUserIds(offset = 0, limit = 10) == listOf(alice.id))

        // Fetch children in a batch instead of issuing one query per user.
        val relation = hasMany(Users.id, pending, Todos.userId)
        val loaded = from(Users).select().where { enabled eq true }.limit(20)
            .include(relation).runOn(database)
        println("With pending todos: $loaded")

        // SQL executes at runOn; collection transformations happen afterwards.
        val names = from(Users).select { name }.runOn(database).map { it.uppercase() }
        check(names == listOf("ALICE CHEN"))
        check(users.page(afterId = 0, namePattern = "Alice%") == listOf(renamed))
        check(users.page(afterId = alice.id, namePattern = "%").isEmpty())

        // Parameterized SQL uses explicit Mapping objects for DTO construction.
        check(users.summary(alice.id) == UserSummary(alice.id, "Alice Chen"))
        val stats = users.stats(true)
        check(stats == listOf(UserStats(alice.id, "Alice Chen", 2)))
        println("SQL stats: $stats")
        check(alice.name == "Alice")

        // Generated delete helpers return commands; RETURNING can read deleted rows.
        check(Todos.deleteByUserId(alice.id).runOn(database) == 2L)
        check(Users.deleteById(alice.id).returning().one().runOn(database) == renamed)
        println("Deleted: 2 todos and 1 user")
        check(events.any { it.sql.parameterSets.size == 2 })
    } finally { Files.deleteIfExists(path) }
}
