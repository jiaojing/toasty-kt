package toasty.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.core.Capabilities
import toasty.core.ColumnDef
import toasty.core.ColumnId
import toasty.core.Connection
import toasty.core.Connector
import toasty.core.DbSchema
import toasty.core.ExecResponse
import toasty.core.Expr
import toasty.core.InvalidResult
import toasty.core.InvalidStatement
import toasty.core.InvalidTransaction
import toasty.core.Operation
import toasty.core.RowShape
import toasty.core.ScalarType
import toasty.core.Statement
import toasty.core.TableDef
import toasty.core.TableId
import toasty.core.TransactionAction
import toasty.core.UnsupportedFeature
import toasty.core.Value
import toasty.core.ValueType
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BatchContractTest {
    private val table = TableId("records")
    private val id = ColumnId(table, "id")
    private val label = ColumnId(table, "label")
    private val types = listOf(ValueType(ScalarType.LONG), ValueType(ScalarType.STRING, nullable = true))
    private val schema = DbSchema(listOf(TableDef(table, listOf(
        ColumnDef(id, types[0], primaryKey = true), ColumnDef(label, types[1]),
    ))))
    private val select = Statement.Select(table, listOf(id, label))
    private val batch = BatchReadPlan(select, id, select, id)
    private fun rows(vararg records: List<Value>) = ExecResponse.Rows(RowShape(types), records.toList())

    private class Recording(
        override val capabilities: Capabilities = Capabilities(sql = true, transactions = true, maxBindParameters = 2),
        val action: suspend (Operation) -> ExecResponse = { ExecResponse.Completed },
    ) : Connector {
        var opened = 0
        var closed = 0
        val operations = mutableListOf<Operation>()
        override suspend fun connect(): Connection {
            opened++
            return object : Connection {
                override suspend fun execute(schema: DbSchema, operation: Operation): ExecResponse {
                    operations += operation
                    return action(operation)
                }
                override suspend fun close() { closed++ }
            }
        }
    }

    @Test
    fun `batch keys are deduplicated and NULL inputs are excluded before binding`() = runBlocking {
        var queries = 0
        val connector = Recording { operation ->
            if (operation !is Operation.QuerySql) ExecResponse.Completed else if (queries++ == 0) rows(
                listOf(Value.Int64(1), Value.Text("x")), listOf(Value.Int64(2), Value.Text("x")),
                listOf(Value.Int64(3), Value.Null), listOf(Value.Int64(4), Value.Text("y")),
            ) else rows(listOf(Value.Int64(10), Value.Text("x")), listOf(Value.Int64(20), Value.Text("y")))
        }
        val result = Db(schema, connector).execute(batch.copy(parentKey = label, foreignKey = label))
        assertEquals(4, result.parents.rows.size)
        assertEquals(setOf(Value.Text("x"), Value.Text("y")), result.childrenByKey.keys)
        val child = connector.operations.filterIsInstance<Operation.QuerySql>().last().statement as Statement.Select
        assertEquals(listOf(Value.Text("x"), Value.Text("y")), (child.where as Expr.In).values)
        assertEquals(2, queries)
        assertEquals(1, connector.opened)
        assertEquals(1, connector.closed)
    }

    @Test
    fun `invalid batch structure IN types capabilities and parameter budgets fail before I O`() = runBlocking {
        val connector = Recording()
        val db = Db(schema, connector)
        val invalid = listOf(
            batch.copy(parent = select.copy(projection = listOf(toasty.core.SelectItem(Expr.Column(label))))),
            batch.copy(foreignKey = label),
            batch.copy(children = select.copy(limit = 1)),
            batch.copy(children = select.copy(offset = 0)),
            batch.copy(children = select.copy(where = Expr.In(Expr.Column(id), listOf(Value.Text("bad"))))),
        )
        invalid.forEach { assertFailsWith<InvalidStatement> { db.execute(it) } }
        // Pattern plus escape use the whole budget, leaving no slot for even one relation key.
        assertFailsWith<UnsupportedFeature> {
            db.execute(batch.copy(children = select.copy(where = Expr.Like(Expr.Column(label), "A!_%", '!'))))
        }
        assertFailsWith<UnsupportedFeature> {
            db.execute(select.copy(where = Expr.In(Expr.Column(id), listOf(Value.Int64(1), Value.Int64(2), Value.Int64(3)))))
        }
        val noTransactions = Recording(Capabilities(sql = true))
        assertFailsWith<UnsupportedFeature> { Db(schema, noTransactions).execute(batch) }
        assertEquals(0, connector.opened)
        assertEquals(0, noTransactions.opened)
    }

    @Test
    fun `malformed child result fails the whole plan and rolls back the owned transaction`() = runBlocking {
        var queries = 0
        val connector = Recording { operation ->
            if (operation !is Operation.QuerySql) ExecResponse.Completed else if (queries++ == 0) {
                rows(listOf(Value.Int64(1), Value.Text("parent")))
            } else ExecResponse.Rows(RowShape(listOf(types[0])), listOf(listOf(Value.Int64(1))))
        }
        assertFailsWith<InvalidResult> { Db(schema, connector).execute(batch) }
        assertEquals(Operation.Transaction(TransactionAction.ROLLBACK), connector.operations.last())
        assertEquals(1, connector.closed)
    }

    @Test(timeout = 10_000)
    fun `one transaction gate protects the entire dependent plan`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var queries = 0
        val connector = Recording { operation ->
            if (operation !is Operation.QuerySql) ExecResponse.Completed else {
                if (++queries == 2) { entered.complete(Unit); release.await() }
                rows(listOf(Value.Int64(1), Value.Text("record")))
            }
        }
        lateinit var escaped: Transaction
        Db(schema, connector).transaction { tx ->
            escaped = tx
            coroutineScope {
                val reading = async { tx.execute(batch) }
                entered.await()
                try { assertFailsWith<InvalidTransaction> { tx.execute(select) } } finally { release.complete(Unit) }
                assertEquals(1, reading.await().parents.rows.size)
            }
        }
        assertEquals(2, queries)
        assertEquals(1, connector.opened)
        assertFailsWith<InvalidTransaction> { escaped.execute(batch.copy(children = select.copy(limit = 1))) }
        assertEquals(1, connector.closed)
    }
}
