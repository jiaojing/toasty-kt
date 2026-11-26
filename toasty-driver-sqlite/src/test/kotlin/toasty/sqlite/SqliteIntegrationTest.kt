package toasty.sqlite

import toasty.core.Assignment
import toasty.core.ColumnDef
import toasty.core.ColumnId
import toasty.core.ConnectionClosed
import toasty.core.ConstraintViolation
import toasty.core.DbSchema
import toasty.core.Direction
import toasty.core.ExecResponse
import toasty.core.Expr
import toasty.core.InvalidTransaction
import toasty.core.Operation
import toasty.core.Order
import toasty.core.ScalarType
import toasty.core.Statement
import toasty.core.TableDef
import toasty.core.TableId
import toasty.core.TransactionAction
import toasty.core.Value
import toasty.core.ValueType
import toasty.runtime.Db
import toasty.runtime.Transaction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SqliteIntegrationTest {
    private val users = TableId("users")
    private val id = ColumnId(users, "id")
    private val name = ColumnId(users, "name")
    private val email = ColumnId(users, "email")
    private val enabled = ColumnId(users, "enabled")
    private val schema = DbSchema(listOf(TableDef(users, listOf(
        ColumnDef(id, ValueType(ScalarType.LONG), primaryKey = true, autoIncrement = true),
        ColumnDef(name, ValueType(ScalarType.STRING)),
        ColumnDef(email, ValueType(ScalarType.STRING, nullable = true), unique = true),
        ColumnDef(enabled, ValueType(ScalarType.BOOLEAN)),
    ))))
    private val select = Statement.Select(users, listOf(id, name, email, enabled))

    private fun insert(person: String, address: Value = Value.Null) = Statement.Insert(
        users,
        listOf(Assignment(name, Value.Text(person)), Assignment(email, address), Assignment(enabled, Value.Bool(true))),
        returning = select.projection.map { (it.expression as Expr.Column).id },
    )

    private fun byId(value: Value) = Expr.Eq(Expr.Column(id), Expr.Literal(value))
    private fun ExecResponse.rows(): List<List<Value>> = (this as ExecResponse.Rows).rows

    private suspend fun database(block: suspend (Db, SqliteConnector) -> Unit) {
        val file = Files.createTempFile("toasty-integration-", ".db")
        try {
            val connector = SqliteConnector(file)
            connector.createSchema(schema)
            block(Db(schema, connector), connector)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun `CRUD binds values and returns database generated keys`() = runBlocking {
        database { db, _ ->
            val payload = "Alice'); DROP TABLE users; --"
            val created = db.execute(insert(payload, Value.Text("alice@example.com"))).rows().single()
            assertTrue((created[0] as Value.Int64).value > 0)
            assertEquals(listOf(Value.Text(payload), Value.Text("alice@example.com"), Value.Bool(true)), created.drop(1))
            val found = db.execute(select.copy(where = Expr.Eq(Expr.Column(name), Expr.Literal(Value.Text(payload)))))
            assertEquals(listOf(created), found.rows())

            val changed = db.execute(Statement.Update(
                users, listOf(Assignment(name, Value.Text("Alice"))), where = byId(created[0]),
            ))
            assertEquals(ExecResponse.Affected(1), changed)
            val removed = db.execute(Statement.Delete(users, byId(created[0])))
            assertEquals(ExecResponse.Affected(1), removed)
            assertEquals(emptyList(), db.execute(select).rows())
        }
    }

    @Test
    fun `omitting an assignment preserves a field while explicit NULL clears it`() = runBlocking {
        database { db, _ ->
            val created = db.execute(insert("Alice", Value.Text("a@example.com"))).rows().single()
            val updated = db.execute(Statement.Update(
                users, listOf(Assignment(email, Value.Null)), byId(created[0]), returning = select.projection.map { (it.expression as Expr.Column).id },
            )).rows().single()
            assertEquals(Value.Text("Alice"), updated[1])
            assertEquals(Value.Null, updated[2])
            val nulls = db.execute(select.copy(where = Expr.IsNull(Expr.Column(email))))
            assertEquals(listOf(updated), nulls.rows())
            val deleted = db.execute(Statement.Delete(users, byId(created[0]), returning = listOf(name)))
            assertEquals(listOf(listOf(Value.Text("Alice"))), deleted.rows())
        }
    }

    @Test
    fun `ordering limit zero false and long boundaries round trip`() = runBlocking {
        database { db, _ ->
            for ((key, person) in listOf(Long.MIN_VALUE to "A", Long.MAX_VALUE to "Z")) {
                db.execute(Statement.Insert(users, listOf(
                    Assignment(id, Value.Int64(key)), Assignment(name, Value.Text(person)),
                    Assignment(enabled, Value.Bool(false)),
                )))
            }
            val top = db.execute(select.copy(orderBy = listOf(Order(id, Direction.DESC)), limit = 1)).rows().single()
            assertEquals(Value.Int64(Long.MAX_VALUE), top[0])
            assertEquals(Value.Bool(false), top[3])
            assertEquals(emptyList(), db.execute(select.copy(limit = 0)).rows())
            assertEquals(Value.Int64(Long.MIN_VALUE), db.execute(select.copy(where = byId(Value.Int64(Long.MIN_VALUE))))
                .rows().single()[0])
        }
    }

    @Test
    fun `successful transaction commits and exception rolls back every write`() = runBlocking {
        database { db, _ ->
            db.transaction { tx ->
                tx.execute(insert("committed"))
                assertEquals(1, tx.execute(select).rows().size)
            }
            val failure = IllegalStateException("abort")
            val thrown = assertFailsWith<IllegalStateException> {
                db.transaction { tx ->
                    tx.execute(insert("rolled back one"))
                    tx.execute(insert("rolled back two"))
                    throw failure
                }
            }
            assertEquals(failure.message, thrown.message)
            assertEquals(listOf(Value.Text("committed")), db.execute(select).rows().map { it[1] })
        }
    }

    @Test(timeout = 10_000)
    fun `cancelling transaction rolls back before releasing session`() = runBlocking {
        database { db, _ ->
            coroutineScope {
                val inserted = CompletableDeferred<Unit>()
                val job = launch {
                    db.transaction { tx ->
                        tx.execute(insert("cancelled"))
                        inserted.complete(Unit)
                        awaitCancellation()
                    }
                }
                inserted.await()
                job.cancelAndJoin()
                assertTrue(job.isCancelled)
            }
            assertEquals(emptyList(), db.execute(select).rows())
        }
    }

    @Test
    fun `transaction rejects parent database nested scope and escaped handle`() = runBlocking {
        database { db, _ ->
            var escaped: Transaction? = null
            db.transaction { tx ->
                escaped = tx
                assertFailsWith<InvalidTransaction> { db.execute(insert("outside")) }
                assertFailsWith<InvalidTransaction> { db.transaction { it.execute(insert("nested")) } }
                tx.execute(insert("inside"))
            }
            assertFailsWith<InvalidTransaction> { escaped!!.execute(select) }
            assertEquals(listOf(Value.Text("inside")), db.execute(select).rows().map { it[1] })
        }
    }

    @Test
    fun `constraints are classified and failed transaction is rolled back`() = runBlocking {
        database { db, _ ->
            db.execute(insert("original", Value.Text("same@example.com")))
            assertFailsWith<ConstraintViolation> {
                db.transaction { tx ->
                    tx.execute(insert("should roll back"))
                    tx.execute(insert("duplicate", Value.Text("same@example.com")))
                }
            }
            assertEquals(listOf(Value.Text("original")), db.execute(select).rows().map { it[1] })
        }
    }

    @Test
    fun `closing active connection rolls back close is idempotent and execution stops`() = runBlocking {
        database { db, connector ->
            val connection = connector.connect()
            connection.execute(schema, Operation.Transaction(TransactionAction.BEGIN))
            connection.execute(schema, Operation.QuerySql(insert("not committed")))
            connection.close()
            connection.close()
            assertFailsWith<ConnectionClosed> { connection.execute(schema, Operation.QuerySql(select)) }
            assertEquals(emptyList(), db.execute(select).rows())
        }
    }

    @Test
    fun `quoted table and column names remain identifiers`() = runBlocking {
        val file = Files.createTempFile("toasty-identifiers-", ".db")
        try {
            val table = TableId("records\"; DROP TABLE users; --")
            val column = ColumnId(table, "select\"value")
            val quotedSchema = DbSchema(listOf(TableDef(table, listOf(ColumnDef(column, ValueType(ScalarType.STRING))))))
            val connector = SqliteConnector(file)
            connector.createSchema(quotedSchema)
            val db = Db(quotedSchema, connector)
            db.execute(Statement.Insert(table, listOf(Assignment(column, Value.Text("safe")))))
            assertEquals(listOf(listOf(Value.Text("safe"))), db.execute(Statement.Select(table, listOf(column))).rows())
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
