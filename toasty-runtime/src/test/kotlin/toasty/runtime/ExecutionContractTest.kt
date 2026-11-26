package toasty.runtime

import toasty.core.Assignment
import toasty.core.Capabilities
import toasty.core.ColumnDef
import toasty.core.ColumnId
import toasty.core.ConflictAction
import toasty.core.Comparison
import toasty.core.Connection
import toasty.core.Connector
import toasty.core.DbSchema
import toasty.core.ExecResponse
import toasty.core.Expr
import toasty.core.InvalidStatement
import toasty.core.InvalidTransaction
import toasty.core.InsertConflict
import toasty.core.Operation
import toasty.core.RawSql
import toasty.core.RowShape
import toasty.core.ScalarType
import toasty.core.Statement
import toasty.core.TableDef
import toasty.core.TableId
import toasty.core.TransactionAction
import toasty.core.TypedValue
import toasty.core.UnsupportedFeature
import toasty.core.Value
import toasty.core.ValueType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class ExecutionContractTest {
    private val table = TableId("users")
    private val id = ColumnId(table, "id")
    private val name = ColumnId(table, "name")
    private val schema = DbSchema(listOf(TableDef(table, listOf(
        ColumnDef(id, ValueType(ScalarType.LONG), primaryKey = true, autoIncrement = true),
        ColumnDef(name, ValueType(ScalarType.STRING)),
    ))))
    private val select = Statement.Select(table, listOf(id, name))

    @Test
    fun `conflict targets update assignments and incoming scopes are validated before connecting`() = runBlocking {
        val connector = RecordingConnector(Capabilities(sql = true, targetedConflictIgnore = true, targetedConflictUpdate = true))
        val db = Db(schema, connector)
        val insert = Statement.Insert(table, listOf(Assignment(name, Value.Text("Alice"))))
        val incoming = Expr.Incoming(name)
        val other = ColumnId(TableId("other"), "id")
        fun conflict(target: ColumnId, values: List<Assignment>) = insert.copy(conflict = InsertConflict(target, ConflictAction.Update(values)))
        val invalid = listOf(
            insert.copy(conflict = InsertConflict(emptyList(), ConflictAction.DoNothing)),
            insert.copy(conflict = InsertConflict(listOf(id, id), ConflictAction.DoNothing)),
            insert.copy(conflict = InsertConflict(listOf(id, name), ConflictAction.DoNothing)),
            insert.copy(conflict = InsertConflict(name, ConflictAction.DoNothing)),
            insert.copy(conflict = InsertConflict(other, ConflictAction.DoNothing)),
            conflict(id, emptyList()),
            conflict(id, listOf(Assignment(id, incoming))),
            conflict(id, listOf(Assignment(name, Expr.Incoming(other)))),
            conflict(id, listOf(Assignment(other, Value.Int64(1)))),
            conflict(id, listOf(Assignment(name, incoming), Assignment(name, incoming))),
            conflict(id, listOf(Assignment(id, Expr.Aggregate(toasty.core.AggregateFunction.COUNT)))),
            conflict(id, listOf(Assignment(name, Value.Null))),
            insert.copy(values = listOf(Assignment(name, incoming))),
            select.copy(projection = listOf(toasty.core.SelectItem(incoming))),
            select.copy(where = Expr.Eq(incoming, Expr.Literal(Value.Text("Alice")))),
            select.copy(orderBy = listOf(toasty.core.Order(incoming))),
            select.copy(groupBy = listOf(incoming)),
            select.copy(having = Expr.Eq(incoming, Expr.Literal(Value.Text("Alice")))),
            Statement.Update(table, listOf(Assignment(name, incoming))),
            Statement.Delete(table, Expr.IsNull(incoming)),
        )
        invalid.forEach { assertFailsWith<InvalidStatement> { db.execute(it) } }
        val generatedOnly = DbSchema(listOf(TableDef(table, listOf(schema.table(table).column(id)))))
        assertFailsWith<InvalidStatement> {
            Db(generatedOnly, connector).execute(Statement.Insert(table, emptyList(), conflict = InsertConflict(id, ConflictAction.DoNothing)))
        }
        assertEquals(0, connector.opened)
    }

    @Test
    fun `targeted conflict capabilities and every update binding are checked before connecting`() = runBlocking {
        val insert = Statement.Insert(table, listOf(Assignment(name, Value.Text("Alice")))).copy(
            conflict = InsertConflict(id, ConflictAction.DoNothing))
        val update = insert.copy(conflict = InsertConflict(id, ConflictAction.Update(listOf(Assignment(name, Expr.Incoming(name))))))
        val unsupported = RecordingConnector()
        assertFailsWith<UnsupportedFeature> { Db(schema, unsupported).execute(insert) }
        assertFailsWith<UnsupportedFeature> { Db(schema, unsupported).execute(update) }
        assertEquals(0, unsupported.opened)
        val ignoreOnly = RecordingConnector(Capabilities(sql = true, targetedConflictIgnore = true))
        val db = Db(schema, ignoreOnly)
        db.execute(insert)
        assertFailsWith<UnsupportedFeature> { db.execute(update) }
        assertEquals(1, ignoreOnly.opened)
        val limited = RecordingConnector(Capabilities(sql = true, targetedConflictUpdate = true, maxBindParameters = 1))
        val limitedDb = Db(schema, limited)
        limitedDb.execute(update)
        assertFailsWith<UnsupportedFeature> {
            limitedDb.execute(update.copy(conflict = InsertConflict(id, ConflictAction.Update(listOf(Assignment(name, Value.Text("updated")))))))
        }
        assertFailsWith<UnsupportedFeature> { limitedDb.execute(update.copy(returning = listOf(id))) }
        assertEquals(1, limited.opened)
    }

    private class RecordingConnector(
        override val capabilities: Capabilities = Capabilities(sql = true, transactions = true),
        private val execute: suspend (Operation) -> ExecResponse = { ExecResponse.Completed },
        private val closeFailure: Throwable? = null,
    ) : Connector {
        var opened = 0
        var closed = 0
        val operations = mutableListOf<Operation>()
        override suspend fun connect(): Connection {
            opened++
            return object : Connection {
                override suspend fun execute(schema: DbSchema, operation: Operation): ExecResponse {
                    operations += operation
                    return execute(operation)
                }
                override suspend fun close() {
                    closed++
                    closeFailure?.let { throw it }
                }
            }
        }
    }

    @Test
    fun `planner rejects invalid fields types missing values and NULL equality before opening a session`() = runBlocking {
        val connector = RecordingConnector()
        val db = Db(schema, connector)
        val invalid = listOf(
            select.copy(projection = listOf(toasty.core.SelectItem(Expr.Column(ColumnId(TableId("other"), "id"))))),
            Statement.Update(table, listOf(Assignment(name, Value.Int64(1)))),
            Statement.Insert(table, emptyList()),
            select.copy(where = Expr.Eq(Expr.Column(name), Expr.Literal(Value.Null))),
            select.copy(where = Expr.Column(name)),
            select.copy(where = Expr.Compare(Expr.Column(id), Comparison.GT, Expr.Literal(Value.Text("bad")))),
            select.copy(where = Expr.Compare(Expr.Column(id), Comparison.LTE, Expr.Literal(Value.Null))),
            select.copy(where = Expr.Compare(Expr.Literal(Value.Bool(true)), Comparison.GT, Expr.Literal(Value.Bool(false)))),
            select.copy(where = Expr.Compare(Expr.Literal(Value.Bytes(byteArrayOf(1))), Comparison.LT, Expr.Literal(Value.Bytes(byteArrayOf(2))))),
            select.copy(where = Expr.Or(listOf(Expr.Column(name)))),
            select.copy(where = Expr.Or(emptyList())),
            select.copy(where = Expr.Not(Expr.Column(name))),
            select.copy(where = Expr.Like(Expr.Column(id), "%")),
            select.copy(where = Expr.Like(Expr.Column(name), "%", '\u0000')),
            select.copy(where = Expr.Not(Expr.IsNull(Expr.Column(ColumnId(TableId("other"), "id"))))),
            select.copy(where = Expr.Eq(Expr.Literal(Value.Json("{}")), Expr.Literal(Value.Json("{}")))),
            select.copy(where = Expr.Compare(Expr.Literal(Value.Json("{}")), Comparison.GT, Expr.Literal(Value.Json("{}")))),
            select.copy(where = Expr.In(Expr.Literal(Value.Json("{}")), listOf(Value.Json("{}")))),
            select.copy(limit = -1),
            select.copy(offset = -1),
            select.copy(projection = listOf(toasty.core.SelectItem(Expr.Column(name))), distinct = true, orderBy = listOf(toasty.core.Order(id))),
        )
        invalid.forEach { statement -> assertFailsWith<InvalidStatement> { db.execute(statement) } }
        assertEquals(0, connector.opened)
    }

    @Test
    fun `aggregate scope grouping and expression assignment errors fail before I O`() = runBlocking {
        val connector = RecordingConnector()
        val db = Db(schema, connector)
        val count = Expr.Aggregate(toasty.core.AggregateFunction.COUNT)
        fun item(expr: Expr) = toasty.core.SelectItem(expr)
        fun arithmetic(a: Expr, b: Expr) = Expr.Arithmetic(a, toasty.core.ArithmeticOperator.ADD, b)
        val cId = Expr.Column(id)
        val cName = Expr.Column(name)
        val invalid = listOf(
            select.copy(projection = listOf(item(cId), item(count))),
            select.copy(projection = listOf(item(count)), orderBy = listOf(toasty.core.Order(id))),
            select.copy(projection = listOf(item(count)), having = Expr.Eq(cName, Expr.Literal(Value.Text("x")))),
            select.copy(projection = listOf(item(cName)), groupBy = listOf(cId)),
            select.copy(projection = listOf(item(count)), groupBy = listOf(count)),
            select.copy(projection = listOf(item(count)), where = Expr.Compare(count, Comparison.GT, Expr.Literal(Value.Int64(0)))),
            select.copy(projection = listOf(item(Expr.Aggregate(toasty.core.AggregateFunction.MIN, count)))),
            select.copy(projection = listOf(item(Expr.Aggregate(toasty.core.AggregateFunction.MIN)))),
            select.copy(having = Expr.Eq(cId, Expr.Literal(Value.Int64(1)))),
            select.copy(projection = listOf(item(arithmetic(cId, cName)))),
            select.copy(projection = listOf(item(arithmetic(cName, Expr.Literal(Value.Text("x")))))),
            select.copy(projection = listOf(item(arithmetic(cId, Expr.Column(ColumnId(TableId("other"), "id")))))),
            select.copy(projection = listOf(item(Expr.Literal(Value.Null)))),
            Statement.Update(table, listOf(Assignment(id, count))),
            Statement.Update(table, listOf(Assignment(id, arithmetic(cId, Expr.Literal(Value.Null))))),
            Statement.Insert(table, listOf(Assignment(name, cName))),
        )
        invalid.forEach { assertFailsWith<InvalidStatement> { db.execute(it) } }
        assertEquals(0, connector.opened)
    }

    @Test
    fun `all repeated expression occurrences count towards the bind budget before I O`() = runBlocking {
        val connector = RecordingConnector(Capabilities(sql = true, maxBindParameters = 3))
        val db = Db(schema, connector)
        val shifted = Expr.Arithmetic(Expr.Column(id), toasty.core.ArithmeticOperator.ADD, Expr.Literal(Value.Int64(1)))
        val min = Expr.Aggregate(toasty.core.AggregateFunction.MIN, shifted)
        assertFailsWith<UnsupportedFeature> {
            db.execute(select.copy(projection = listOf(toasty.core.SelectItem(min)),
                having = Expr.Compare(min, Comparison.GT, Expr.Literal(Value.Int64(0))),
                orderBy = listOf(toasty.core.Order(min))))
        }
        assertFailsWith<UnsupportedFeature> {
            db.execute(Statement.Update(table, listOf(Assignment(id, shifted)), Expr.And(listOf(
                Expr.Compare(shifted, Comparison.GT, Expr.Literal(Value.Int64(1))),
                Expr.Compare(Expr.Column(id), Comparison.LT, Expr.Literal(Value.Int64(10))),
            ))))
        }
        assertEquals(0, connector.opened)
    }

    @Test
    fun `nested comparisons and LIKE count every binding before opening a connection`() = runBlocking {
        val connector = RecordingConnector(Capabilities(sql = true, maxBindParameters = 3))
        val predicate = Expr.Or(listOf(
            Expr.Compare(Expr.Column(id), Comparison.GTE, Expr.Literal(Value.Int64(10))),
            Expr.Not(Expr.Like(Expr.Column(name), "A!_%", '!')),
        ))
        assertFailsWith<UnsupportedFeature> { Db(schema, connector).execute(select.copy(where = predicate, limit = 10)) }
        assertEquals(0, connector.opened)
    }

    @Test
    fun `offset counts one binding and distinct output ordering does not bind its expression twice`() = runBlocking {
        val connector = RecordingConnector(Capabilities(sql = true, maxBindParameters = 2))
        val shifted = Expr.Arithmetic(Expr.Column(id), toasty.core.ArithmeticOperator.ADD, Expr.Literal(Value.Int64(1)))
        val statement = select.copy(projection = listOf(toasty.core.SelectItem(shifted)), distinct = true,
            orderBy = listOf(toasty.core.Order(shifted)), offset = 1)
        val db = Db(schema, connector)
        db.execute(statement)
        assertEquals(1, connector.opened)
        assertFailsWith<UnsupportedFeature> { db.execute(statement.copy(limit = 2)) }
        assertFailsWith<UnsupportedFeature> { db.execute(statement.copy(distinct = false)) }
        assertEquals(1, connector.opened)
    }

    @Test
    fun `unsupported SQL RETURNING and transaction capabilities fail before connecting`() = runBlocking {
        val noSql = RecordingConnector(Capabilities())
        assertFailsWith<UnsupportedFeature> { Db(schema, noSql).execute(select) }
        assertEquals(0, noSql.opened)
        val noReturning = RecordingConnector(Capabilities(sql = true))
        val db = Db(schema, noReturning)
        assertFailsWith<UnsupportedFeature> {
            db.execute(Statement.Insert(table, listOf(Assignment(name, Value.Text("Alice"))), listOf(id)))
        }
        assertFailsWith<UnsupportedFeature> { db.transaction { } }
        assertEquals(0, noReturning.opened)
    }

    @Test
    fun `raw SQL capability and parameter budget fail before opening a session`() = runBlocking {
        val value = TypedValue(ValueType(ScalarType.LONG), Value.Int64(1))
        val statement = RawSql("UPDATE users SET name = ? WHERE id = ?", listOf(value, value))
        val unsupported = RecordingConnector()
        assertFailsWith<UnsupportedFeature> { Db(schema, unsupported).execute(statement) }
        assertEquals(0, unsupported.opened)
        val limited = RecordingConnector(Capabilities(sql = true, rawSql = true, maxBindParameters = 1))
        assertFailsWith<UnsupportedFeature> { Db(schema, limited).execute(statement) }
        assertEquals(0, limited.opened)
    }

    @Test
    fun `runtime dispatches a structured operation and closes the session`() = runBlocking {
        val response = ExecResponse.Rows(RowShape(listOf(ValueType(ScalarType.LONG), ValueType(ScalarType.STRING))), emptyList())
        val connector = RecordingConnector(execute = { response })
        assertSame(response, Db(schema, connector).execute(select))
        assertEquals(listOf<Operation>(Operation.QuerySql(select)), connector.operations)
        assertEquals(1, connector.opened)
        assertEquals(1, connector.closed)
    }

    @Test
    fun `operation failure remains primary when closing also fails`() = runBlocking {
        val failure = IllegalStateException("execution")
        val cleanup = IllegalStateException("close")
        val connector = RecordingConnector(execute = { throw failure }, closeFailure = cleanup)
        val thrown = assertFailsWith<IllegalStateException> { Db(schema, connector).execute(select) }
        // Coroutine stack-trace recovery may copy exceptions; their identity is not the contract.
        assertEquals(failure.message, thrown.message)
        assertEquals(listOf(cleanup.message), thrown.suppressed.map { it.message })
        assertEquals(1, connector.closed)
    }

    @Test
    fun `transaction uses one session and explicit lifecycle operations`() = runBlocking {
        val connector = RecordingConnector()
        Db(schema, connector).transaction { tx -> tx.execute(select) }
        assertEquals(listOf(
            Operation.Transaction(TransactionAction.BEGIN),
            Operation.QuerySql(select),
            Operation.Transaction(TransactionAction.COMMIT),
        ), connector.operations)
        assertEquals(1, connector.opened)
        assertEquals(1, connector.closed)
    }

    @Test
    fun `rollback and close failures are suppressed on the original block exception`() = runBlocking {
        val failure = IllegalStateException("block")
        val rollback = IllegalStateException("rollback")
        val cleanup = IllegalStateException("close")
        val connector = RecordingConnector(execute = {
            if (it == Operation.Transaction(TransactionAction.ROLLBACK)) throw rollback
            ExecResponse.Completed
        }, closeFailure = cleanup)
        val thrown = assertFailsWith<IllegalStateException> {
            Db(schema, connector).transaction<Unit> { throw failure }
        }
        assertEquals(failure.message, thrown.message)
        assertEquals(listOf(rollback.message, cleanup.message), thrown.suppressed.map { it.message })
        assertEquals(1, connector.closed)
    }

    @Test(timeout = 10_000)
    fun `concurrent use of a transaction is rejected without dispatching another operation`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val connector = RecordingConnector(execute = {
            if (it is Operation.QuerySql) {
                entered.complete(Unit)
                release.await()
            }
            ExecResponse.Completed
        })
        Db(schema, connector).transaction { tx ->
            coroutineScope {
                val first = async { tx.execute(select) }
                entered.await()
                try {
                    assertFailsWith<InvalidTransaction> { tx.execute(select) }
                    assertFailsWith<InvalidTransaction> { tx.execute(RawSql("SELECT 1")) }
                } finally {
                    release.complete(Unit)
                }
                first.await()
            }
        }
        assertEquals(1, connector.operations.count { it is Operation.QuerySql })
    }
}
