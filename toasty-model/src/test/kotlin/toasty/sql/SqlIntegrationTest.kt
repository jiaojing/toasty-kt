package toasty.sql

import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.core.Connection
import toasty.core.Connector
import toasty.core.DbSchema
import toasty.core.ExecResponse
import toasty.core.InvalidResult
import toasty.core.InvalidStatement
import toasty.core.InvalidTransaction
import toasty.core.Operation
import toasty.core.RawSql
import toasty.core.RowShape
import toasty.core.Statement
import toasty.core.UnsupportedFeature
import toasty.core.Value
import toasty.model.*
import toasty.Database
import toasty.runtime.Executor
import toasty.sqlite.SqliteConnector
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private data class SqlAccount(val id: Long, val name: String, val enabled: Boolean, val note: String?)
private data class SqlTask(val userId: Long, val title: String)

private object Accounts : Table<SqlAccount>("sql_users") {
    val id = long("id", key = true, auto = true)
    val name = string("name")
    val enabled = boolean("enabled")
    val note = string("note").nullable()
    override fun decode(row: Row<SqlAccount>) = SqlAccount(row[id], row[name], row[enabled], row[note])
}

private object Tasks : Table<SqlTask>("sql_todos") {
    val userId = long("user_id")
    val title = string("title")
    override fun decode(row: Row<SqlTask>) = SqlTask(row[userId], row[title])
}

private data class UserStats(val id: Long, val name: String, val total: Long, val firstTitle: String?)

private val Stats = mapping<UserStats> {
    val id = long("user_id")
    val name = string("user_name")
    val total = long("todo_count")
    val first = string("first_title").nullable()

    columns(id, name, total, first) { row ->
        UserStats(row[id], row[name], row[total], row[first])
    }
}

private val Total = mapping<Long> { long("total") }

private val Name = mapping<String> { string("name") }

@JvmInline
private value class SqlUserId(val value: Long)

private val sqlUserIds = LongCodec.transform(encode = SqlUserId::value, decode = ::SqlUserId)

class SqlIntegrationTest {
    private class Observed(private val inner: Connector) : Connector {
        override val capabilities = inner.capabilities
        val operations = mutableListOf<Operation>()
        val raw get() = operations.filterIsInstance<Operation.RawSql>()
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

                override suspend fun close() {
                    try {
                        connection.close()
                    } finally {
                        closed++
                    }
                }
            }
        }
    }

    private suspend fun database(block: suspend (Database, Observed) -> Unit) {
        val file = Files.createTempFile("toasty-sql-", ".db")
        try {
            val sqlite = SqliteConnector(file)
            val schema = schemaOf(Accounts, Tasks)
            sqlite.createSchema(schema)
            val seed = Database(schema, sqlite)
            for (name in listOf("Alice", "Bob")) Accounts.insert {
                it[Accounts.name] = name; it[enabled] = true
            }.runOn(seed)
            for (title in listOf("z", "a")) Tasks.insert { it[userId] = 1L; it[Tasks.title] = title }.runOn(seed)
            val observed = Observed(sqlite)
            block(Database(schema, observed), observed)
            assertEquals(observed.opened, observed.closed)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun `join aggregate aliases reordered columns and nullable results map without registered tables`() = runBlocking {
        database { _, observed ->
            val text = """
                SELECT COUNT(t.title) AS todo_count, u.name AS user_name, 42 AS unused,
                       u.id AS user_id, MIN(t.title) AS first_title
                FROM sql_users u LEFT JOIN sql_todos t ON t.user_id = u.id
                WHERE u.enabled = ? GROUP BY u.id, u.name ORDER BY u.id
            """.trimIndent()
            val db = Database(observed)
            val query = sql(text).bind(true).rows(Stats)
            assertEquals(listOf(UserStats(1, "Alice", 2, "a"), UserStats(2, "Bob", 0, null)), query.runOn(db))
            assertEquals(listOf("Alice", "Bob"), query.runOn(db).map {
                assertEquals(observed.opened, observed.closed)
                it.name
            })
            assertEquals(listOf(text, text), observed.raw.map { it.statement.text })
            assertEquals(2, observed.opened)
            val count =
                sql("WITH active AS (SELECT * FROM sql_users WHERE enabled = ?) SELECT COUNT(*) AS total FROM active")
                    .bind(true).rows(Total).one().runOn(db)
            assertEquals(2L, count)
        }
    }

    @Test
    fun `bindings remain immutable encode domain values and preserve SQL injection strings and typed NULL`() =
        runBlocking {
            database { db, _ ->
                val dangerous = "Alice'; DELETE FROM sql_users; --"
                assertEquals(
                    1L, sql("UPDATE sql_users SET name = ?, note = ? WHERE id = ?")
                        .bind(dangerous).bind(null, StringCodec.nullable()).bind(1L).runOn(db)
                )
                assertEquals(
                    dangerous,
                    sql("SELECT name FROM sql_users WHERE id = ?").bind(SqlUserId(1L), sqlUserIds).rows(Name).one()
                        .runOn(db)
                )
                val base = sql("SELECT ? AS total")
                val first = base.bind(1L)
                val second = base.bind(2L)
                assertEquals(1L, first.rows(Total).one().runOn(db))
                assertEquals(2L, second.rows(Total).one().runOn(db))
                assertFailsWith<InvalidStatement> { base.rows(Total).one().runOn(db) }
                assertFailsWith<InvalidStatement> { sql("DELETE FROM sql_users WHERE id = ?").runOn(db) }
                assertFailsWith<InvalidStatement> {
                    sql("DELETE FROM sql_users WHERE id = ?").bind(1L).bind(2L).runOn(db)
                }
                assertEquals(2L, sql("SELECT COUNT(*) AS total FROM sql_users").rows(Total).one().runOn(db))
            }
        }

    @Test
    fun `result labels NULL types and explicit affected mode fail without guessing`() = runBlocking {
        database { db, _ ->
            for (text in listOf(
                "SELECT 1 AS wrong WHERE 0",
                "SELECT 1 AS total, 2 AS total",
                "SELECT NULL AS total",
                "SELECT 'bad' AS total",
            )) assertFailsWith<InvalidResult> { sql(text).rows(Total).one().runOn(db) }
            assertFailsWith<InvalidResult> { sql("SELECT 1 AS total").runOn(db) }
            assertFailsWith<RecordNotFound> { sql("SELECT 1 AS total WHERE 0").rows(Total).one().runOn(db) }
            assertNull(sql("SELECT 1 AS total WHERE 0").rows(Total).oneOrNull().runOn(db))
            val row = sql("SELECT name, id, note, enabled FROM sql_users WHERE id = ?").bind(1L).rows(Accounts).one()
                .runOn(db)
            assertEquals("Alice", row.name)
            assertNull(row.note)
            assertEquals(2L, sql("SELECT COUNT(*) FROM sql_users").rows(LongCodec).one().runOn(db))
            assertNull(sql("SELECT NULL").rows(StringCodec.nullable()).one().runOn(db))
            assertFailsWith<InvalidResult> { sql("SELECT 1, 2").rows(LongCodec).one().runOn(db) }
        }
    }

    @Test
    fun `RETURNING executes once with unchanged SQL and cardinality precedes domain construction`() = runBlocking {
        database { db, observed ->
            var calls = 0
            val mapping = mapping<Long> {
                val id = long("total")
                columns(id) { row ->
                    calls++
                    row[id]
                }
            }
            val text = "INSERT INTO sql_users(name, enabled) VALUES ('Carol', 1), ('Dave', 1) RETURNING id AS total"
            assertFailsWith<UnexpectedRecordCount> { sql(text).rows(mapping).one().runOn(db) }
            assertEquals(0, calls)
            assertEquals(listOf(text), observed.raw.map { it.statement.text })
            assertEquals(4L, sql("SELECT COUNT(*) AS total FROM sql_users").rows(Total).one().runOn(db))
            assertNotNull(
                sql("SELECT id AS total FROM sql_users ORDER BY id LIMIT 1").rows(mapping).oneOrNull().runOn(db)
            )
            assertEquals("SELECT id AS total FROM sql_users ORDER BY id LIMIT 1", observed.raw.last().statement.text)
            assertEquals(1, calls)
        }
    }

    @Test
    fun `native SQL shares transaction rollback cancellation and scope with single table commands`() = runBlocking {
        database { db, observed ->
            var expired: Database? = null
            for (failure in listOf(
                IllegalStateException("mapping failed"),
                CancellationException("mapping cancelled")
            )) {
                val thrown = assertFailsWith<Exception> {
                    db.transaction { tx ->
                        expired = tx
                        Accounts.where { id eq 1L }.update { it[name] = "temporary" }.runOn(tx)
                        assertFailsWith<InvalidTransaction> { sql("SELECT 1 AS total").rows(Total).one().runOn(db) }
                        sql("UPDATE sql_users SET note = ? WHERE id = ? RETURNING id AS total").bind("temporary")
                            .bind(1L)
                            .rows(mapping<Long> { columns(long("total")) { throw failure } })
                            .one().runOn(tx)
                    }
                }
                assertEquals(failure.message, thrown.message)
                assertEquals(Operation.Transaction(toasty.core.TransactionAction.ROLLBACK), observed.operations.last())
            }
            assertFailsWith<InvalidTransaction> { sql("SELECT 1 AS total").rows(Total).one().runOn(expired!!) }
            assertEquals("Alice", Accounts.where { id eq 1L }.one().runOn(db).name)
            assertNull(Accounts.where { id eq 1L }.one().runOn(db).note)
            db.transaction { tx ->
                sql("UPDATE sql_users SET name = ? WHERE id = ?").bind("Committed").bind(1L).runOn(tx)
            }
            assertEquals("Committed", Accounts.where { id eq 1L }.one().runOn(db).name)
        }
    }

    @Test
    fun `single statement policy respects SQLite quotes and comments and prevents transaction escape`() = runBlocking {
        database { db, _ ->
            val text = "/* ; COMMIT */ SELECT 'a'';--b' AS [name], ';' AS `extra;`, 1 AS \"another;\"; -- tail ;\n"
            assertEquals("a';--b", sql(text).rows(Name).one().runOn(db))
            assertEquals(1L, sql("SELECT 1 AS total /* to end of input ; COMMIT").rows(Total).one().runOn(db))
            for (invalid in listOf(
                "SELECT 1; DELETE FROM sql_users",
                "/* prefix */ COMMIT",
                "BEGIN",
                "SAVEPOINT x",
                "ROLLBACK",
                "PRAGMA foreign_keys=OFF",
                "SELECT 'unterminated",
                "; SELECT 1",
                "-- empty",
            )) assertFailsWith<InvalidStatement> { sql(invalid).rows(Total).runOn(db) }
            assertEquals(2L, sql("SELECT COUNT(*) AS total FROM sql_users").rows(Total).one().runOn(db))
        }
    }

    @Test
    fun `custom executors retain unsupported defaults and result shape is checked before mapping`() = runBlocking {
        val oldExecutor = object : Executor {
            override val schema = DbSchema(emptyList())
            override suspend fun execute(statement: Statement): ExecResponse = error("Unexpected AST")
        }
        assertFailsWith<UnsupportedFeature> { sql("SELECT 1 AS total").rows(Total).one().runOn(Database(oldExecutor)) }
        val custom = object : Executor {
            override val schema = DbSchema(emptyList())
            override suspend fun execute(statement: Statement): ExecResponse = error("Unexpected AST")
            override suspend fun execute(statement: RawSql): ExecResponse = ExecResponse.Rows(
                RowShape(listOf(StringCodec.type)), listOf(listOf(Value.Text("wrong type"))),
            )
        }
        var called = false
        assertFailsWith<InvalidResult> {
            sql("SELECT 1 AS total").rows(mapping<Long> {
                val total = long("total")
                columns(total) { row ->
                    called = true
                    row[total]
                }
            }).one().runOn(Database(custom))
        }
        assertEquals(false, called)
    }
}
