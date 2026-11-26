package toasty.model

import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.core.Connection
import toasty.core.Connector
import toasty.core.DbSchema
import toasty.core.ExecResponse
import toasty.core.Expr
import toasty.core.InvalidSchema
import toasty.core.InvalidStatement
import toasty.core.InvalidResult
import toasty.core.Operation
import toasty.core.Statement
import toasty.core.RowShape
import toasty.core.TransactionAction
import toasty.core.UnsupportedFeature
import toasty.core.Value
import toasty.runtime.BatchReadPlan
import toasty.runtime.BatchReadResponse
import toasty.Database
import toasty.runtime.Executor
import toasty.sqlite.SqliteConnector
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

private data class Board(val id: Long, val label: String)
private data class Card(val id: Long, val board: Long?, val title: String, val done: Boolean)

private object Boards : Table<Board>("boards") {
    val id = long("id", key = true, auto = true)
    val label = string("label")
    override fun decode(row: Row<Board>) = Board(row[id], row[label])
}

private object Cards : Table<Card>("cards") {
    val id = long("id", key = true, auto = true)
    val board = column("board_id", Codecs.long.nullable())
    val title = string("title")
    val done = boolean("done")
    override fun decode(row: Row<Card>) = Card(row[id], row[board], row[title], row[done])
}

private data class BoardView(val name: String, val titles: List<String>)

class RelationIntegrationTest {
    private class Observed(private val inner: Connector, budget: Int) : Connector {
        override val capabilities = inner.capabilities.copy(maxBindParameters = budget)
        val operations = mutableListOf<Operation>()
        val selects get() = operations.filterIsInstance<Operation.QuerySql>().mapNotNull { it.statement as? Statement.Select }
        var opened = 0
        var closed = 0
        var childFailure: Throwable? = null
        override suspend fun connect(): Connection {
            val connection = inner.connect()
            opened++
            return object : Connection {
                override suspend fun execute(schema: DbSchema, operation: Operation): ExecResponse {
                    operations += operation
                    if (operation is Operation.QuerySql && operation.statement is Statement.Select &&
                        operation.statement.table == Cards.definition.id) childFailure?.let { throw it }
                    return connection.execute(schema, operation)
                }
                override suspend fun close() {
                    try { connection.close() } finally { closed++ }
                }
            }
        }
    }

    private suspend fun database(budget: Int = 999, block: suspend (Database, Observed, List<Long>) -> Unit) {
        val file = Files.createTempFile("toasty-relations-", ".db")
        try {
            val sqlite = SqliteConnector(file)
            val schema = schemaOf(Boards, Cards)
            sqlite.createSchema(schema)
            val seed = Database(schema, sqlite)
            val ids = (1..5).map { index -> Boards.insert { it[label] = "board $index" }.returning(Boards.id).one().runOn(seed) }
            for ((index, id) in ids.withIndex()) {
                if (index == 4) continue // The last parent has no children.
                for (title in listOf("z", "a")) Cards.insert {
                    it[board] = id; it[Cards.title] = title; it[done] = false
                }.runOn(seed)
            }
            Cards.insert { it[board] = null; it[title] = "orphan"; it[done] = false }.runOn(seed)
            val observed = Observed(sqlite, budget)
            block(Database(schema, observed), observed, ids)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun `parent pagination and hidden keys preserve typed domain projections in two selects`() = runBlocking {
        database { db, observed, _ ->
            val relation = hasMany(Boards.id, Cards.where { done eq false }.orderBy { title.asc() }.select { title }, Cards.board)
            val loaded = from(Boards).select { label }.orderBy { id.desc() }.limit(2).include(relation)
                .runOn(db).map { BoardView(it.parent, it.children) }
            assertEquals(listOf(BoardView("board 5", emptyList()), BoardView("board 4", listOf("a", "z"))), loaded)
            assertEquals(2, observed.selects.size)
            assertEquals(listOf(Boards.definition.columns[1].id, Boards.definition.columns[0].id), observed.selects[0].projection.map { (it.expression as Expr.Column).id })
            assertEquals(listOf(Cards.definition.columns[2].id, Cards.definition.columns[1].id), observed.selects[1].projection.map { (it.expression as Expr.Column).id })
            assertEquals(2, observed.selects[0].limit)
            assertEquals(1, observed.opened)
            assertEquals(1, observed.closed)
            assertEquals(Operation.Transaction(TransactionAction.BEGIN), observed.operations.first())
            assertEquals(Operation.Transaction(TransactionAction.COMMIT), observed.operations.last())
        }
    }

    @Test
    fun `computed projections preserve hidden relation keys and grouped relations are rejected`() = runBlocking {
        database { db, observed, ids ->
            val offset = (Cards.id + 100L).alias("offset_id")
            val relation = hasMany(Boards.id, Cards.select { offset }, Cards.board)
            val loaded = Boards.where { id eq ids.first() }.select { (id + 10L).alias("parent_id") }.include(relation).one().runOn(db)
            assertEquals(ids.first() + 10L, loaded.parent)
            assertEquals(2, loaded.children.size)
            assertTrue(loaded.children.all { it > 100L })
            val opened = observed.opened
            assertFailsWith<InvalidStatement> { Boards.select { count() }.include(relation) }
            assertFailsWith<InvalidStatement> { hasMany(Boards.id, Cards.select { count() }, Cards.board) }
            assertFailsWith<InvalidStatement> { Boards.select { label }.distinct().include(relation) }
            assertFailsWith<InvalidStatement> { hasMany(Boards.id, Cards.select { title }.distinct(), Cards.board) }
            assertFailsWith<InvalidStatement> { hasMany(Boards.id, Cards.select().offset(0), Cards.board) }
            assertEquals(opened, observed.opened)
        }
    }

    @Test
    fun `binding budget accounts for child filters and chunks keys without N plus one`() = runBlocking {
        database(budget = 3) { db, observed, _ ->
            val relation = hasMany(Boards.id, Cards.where { done eq false }.select(), Cards.board)
            val loaded = Boards.select().orderBy { id.asc() }.include(relation).runOn(db)
            assertEquals(listOf(2, 2, 2, 2, 0), loaded.map { it.children.size })
            assertEquals(4, observed.selects.size) // parent + ceil(5 / (3 - 1)) child queries
            val batches = observed.selects.drop(1).map { (it.where as Expr.And).predicates.last() as Expr.In }
            assertEquals(listOf(2, 2, 1), batches.map { it.values.size })
            assertEquals(5, batches.flatMap { it.values }.distinct().size)
            assertEquals(1, observed.opened)
            assertEquals(1, observed.closed)
        }
    }

    @Test
    fun `empty parents and zero limit skip the child query and preserve cardinality`() = runBlocking {
        database { db, observed, _ ->
            val relation = hasMany(Boards.id, Cards.select(), Cards.board)
            assertEquals(emptyList(), Boards.where { label eq "missing" }.include(relation).runOn(db))
            assertEquals(1, observed.selects.size)
            assertNull(Boards.select().limit(0).include(relation).oneOrNull().runOn(db))
            assertEquals(2, observed.selects.size)
            assertFailsWith<RecordNotFound> { Boards.where { label eq "missing" }.include(relation).one().runOn(db) }
        }
    }

    @Test
    fun `single verifies parent cardinality before parent child or aggregate mappers`() = runBlocking {
        database { db, _, _ ->
            var calls = 0
            val relation = hasMany(Boards.id, Cards.select(rowMapper(Cards.id) { calls++; it[Cards.id] }), Cards.board)
            val parent = from(Boards).select(rowMapper(Boards.id) { calls++; it[Boards.id] }).orderBy { id.asc() }
            val query = parent.include(relation)
            assertFailsWith<UnexpectedRecordCount> { query.one().runOn(db) }
            assertFailsWith<UnexpectedRecordCount> { query.oneOrNull().runOn(db) }
            assertEquals(0, calls)
            assertEquals(2, parent.limit(1).include(relation).oneOrNull().runOn(db)?.children?.size)
            assertEquals(3, calls) // two children and one parent
        }
    }

    @Test
    fun `existing transaction is reused and aggregate mapper failure rolls back earlier writes`() = runBlocking {
        database { db, observed, _ ->
            val relation = hasMany(Boards.id, Cards.select(), Cards.board)
            assertFailsWith<IllegalStateException> {
                db.transaction { tx ->
                    Boards.insert { it[label] = "rolled back" }.runOn(tx)
                    Boards.where { label eq "board 1" }.include(relation).one().runOn(tx)
                    error("domain failed")
                }
            }
            assertEquals(1, observed.opened)
            assertEquals(1, observed.closed)
            assertEquals(1, observed.operations.count { it == Operation.Transaction(TransactionAction.BEGIN) })
            assertEquals(Operation.Transaction(TransactionAction.ROLLBACK), observed.operations.last())
            assertNull(Boards.where { label eq "rolled back" }.oneOrNull().runOn(db))
        }
    }

    @Test
    fun `child failure and cancellation roll back and release the owned connection`() = runBlocking {
        database { db, observed, _ ->
            val relation = hasMany(Boards.id, Cards.select(), Cards.board)
            for (failure in listOf(IllegalStateException("child failed"), CancellationException("child cancelled"))) {
                observed.childFailure = failure
                try {
                    Boards.select().include(relation).runOn(db)
                    error("Expected child failure")
                } catch (actual: Exception) {
                    assertEquals(failure.message, actual.message)
                }
                assertEquals(Operation.Transaction(TransactionAction.ROLLBACK), observed.operations.last())
                assertEquals(observed.opened, observed.closed)
            }
        }
    }

    @Test
    fun `invalid relation limits keys and exhausted budgets fail before connecting`() = runBlocking {
        database(budget = 1) { db, observed, _ ->
            assertFailsWith<InvalidStatement> { hasMany(Boards.id, Cards.select().limit(1), Cards.board) }
            assertFailsWith<InvalidSchema> { Boards.select().include(hasMany(Boards.label, Cards.select(), Cards.title)) }
            val relation = hasMany(Boards.id, Cards.where { done eq false }.select(), Cards.board)
            assertFailsWith<UnsupportedFeature> { Boards.select().include(relation).runOn(db) }
            assertEquals(0, observed.opened)
        }
    }

    @Test
    fun `IN binds values handles empty and nullable lists and preserves input snapshots`() = runBlocking {
        database { db, observed, ids ->
            val requested = mutableListOf(ids[0], ids[2])
            val query = Boards.where { id.inList(requested) }.orderBy { id.asc() }.select { id }
            requested.clear()
            assertEquals(listOf(ids[0], ids[2]), query.runOn(db))
            assertEquals(emptyList(), Boards.where { id.inList(emptyList()) }.runOn(db))
            assertEquals(2, Cards.where { board.inList(listOf(null, ids[0])) }.runOn(db).size)
            assertEquals(emptyList(), Cards.where { board.inList(listOf(null)) }.runOn(db))
            assertTrue(observed.selects.all { it.where is Expr.In })
        }
    }

    @Test
    fun `custom executors can return batch results and shape mismatches fail before mapping`() = runBlocking {
        val result = BatchReadResponse(
            ExecResponse.Rows(RowShape(listOf(Codecs.long.type, Codecs.string.type)), listOf(listOf(Value.Int64(1), Value.Text("board")))),
            RowShape(listOf(Codecs.string.type)), emptyMap(),
        )
        val executor = object : Executor {
            override val schema = schemaOf(Boards, Cards)
            override suspend fun execute(statement: Statement): ExecResponse = error("Expected batch execution")
            override suspend fun execute(plan: BatchReadPlan): BatchReadResponse = result
        }
        var called = false
        assertFailsWith<InvalidResult> {
            Boards.select(rowMapper(Boards.id, Boards.label) { called = true; Board(it[Boards.id], it[Boards.label]) })
                .include(hasMany(Boards.id, Cards.select(), Cards.board)).one().runOn(Database(executor))
        }
        assertEquals(false, called)
    }
}
