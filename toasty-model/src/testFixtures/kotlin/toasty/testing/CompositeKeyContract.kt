package toasty.testing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import toasty.Database
import toasty.core.*
import toasty.model.*
import kotlin.test.*

@JvmInline private value class OwnerId(val value: Long)
private data class Balance(val owner: OwnerId, val asset: String, val quantity: Long)
private object Balances : Table<Balance>("composite_balances") {
    val owner = long("owner").transform(encode = OwnerId::value, decode = ::OwnerId)
    val asset = string("asset")
    val quantity = long("quantity")
    override val primaryKey = PrimaryKey(owner, asset)
    override fun decode(row: Row<Balance>) = Balance(row[owner], row[asset], row[quantity])
}
private fun balance(owner: Long, asset: String, quantity: Long) = Balances.insert {
    it[Balances.owner] = OwnerId(owner); it[Balances.asset] = asset; it[Balances.quantity] = quantity
}

private data class Holding(val id: Long, val owner: Long, val asset: String, val slot: String, val quantity: Long, val reference: String?)
private object Holdings : Table<Holding>("composite_holdings") {
    val id = long("id", auto = true)
    val owner = long("owner")
    val asset = string("asset")
    val slot = string("slot")
    val quantity = long("quantity")
    val reference = string("reference").nullable()
    override val primaryKey = PrimaryKey(id)
    init { unique(owner, asset); unique(owner, slot); unique(owner, reference) }
    override fun decode(row: Row<Holding>) = Holding(row[id], row[owner], row[asset], row[slot], row[quantity], row[reference])
}
private fun holding(owner: Long, asset: String, slot: String, quantity: Long = 0, reference: String? = null) = Holdings.insert {
    it[Holdings.owner] = owner; it[Holdings.asset] = asset; it[Holdings.slot] = slot
    it[Holdings.quantity] = quantity; it[Holdings.reference] = reference
}

/** Composite constraints are exercised through real DDL and native conflict statements. */
abstract class CompositeKeyContract : InsertConflictContract() {
    @Test
    fun `composite primary keys support domain columns CRUD and reordered conflict targets`() = runBlocking {
        database(schemaOf(Balances)) { db ->
            val original = Balance(OwnerId(1), "BTC", 10)
            assertEquals(original, balance(1, "BTC", 10).returning().one().runOn(db))
            balance(2, "BTC", 20).runOn(db)
            balance(1, "ETH", 30).runOn(db)
            assertFailsWith<ConstraintViolation> { balance(1, "BTC", 99).runOn(db) }
            val proposal = balance(1, "BTC", 5)
            assertEquals(0L, proposal.onConflict(Balances.owner, Balances.asset).doNothing().runOn(db))
            assertNull(proposal.onConflict(Balances.asset, Balances.owner).doNothing().returning().oneOrNull().runOn(db))
            val update = proposal.onConflict(Balances.asset, Balances.owner).doUpdate {
                it[Balances.quantity] = Balances.quantity + incoming(Balances.quantity) + 1L
            }.returning()
            assertEquals(original.copy(quantity = 16), update.one().runOn(db))
            assertEquals(listOf(Value.Int64(1), Value.Text("BTC"), Value.Int64(5), Value.Int64(1)),
                db.preview(update).parameterSets.single().map { it.value })
            assertEquals(1L, Balances.where { (owner eq OwnerId(1)) and (asset eq "ETH") }
                .update { it[quantity] = 40L }.runOn(db))
            assertEquals(20L, Balances.where { (owner eq OwnerId(2)) and (asset eq "BTC") }
                .delete().returning(Balances.quantity).one().runOn(db))
            assertEquals(2, Balances.select().runOn(db).size)
            assertFailsWith<ConstraintViolation> {
                toasty.sql.sql("INSERT INTO composite_balances (owner, asset, quantity) VALUES (?, ?, ?)")
                    .bind(null, LongCodec.nullable()).bind("bad").bind(1L).runOn(db)
            }
        }
    }

    @Test
    fun `composite unique constraints preserve generated ids and unrelated unique errors`() = runBlocking {
        database(schemaOf(Holdings)) { db ->
            val first = holding(1, "BTC", "first", 10).returning().one().runOn(db)
            val second = holding(1, "ETH", "second", 20).returning().one().runOn(db)
            holding(2, "BTC", "first").runOn(db)
            val update = holding(1, "BTC", "unused", 5).onConflict(Holdings.asset, Holdings.owner).doUpdate {
                it[Holdings.quantity] = incoming(Holdings.quantity)
            }
            assertEquals(first.copy(quantity = 5), update.returning().one().runOn(db))
            assertFailsWith<ConstraintViolation> {
                holding(1, "NEW", "second").onConflict(Holdings.owner, Holdings.asset).doNothing().runOn(db)
            }
            assertFailsWith<ConstraintViolation> {
                holding(1, "BTC", "second").onConflict(Holdings.owner, Holdings.asset).doUpdate {
                    it[Holdings.slot] = incoming(Holdings.slot)
                }.runOn(db)
            }
            assertEquals(second, Holdings.where { id eq second.id }.one().runOn(db))
            assertEquals(first.copy(quantity = 5), Holdings.where { id eq first.id }.one().runOn(db))
        }
    }

    @Test
    fun `NULL components in a composite unique constraint remain distinct`() = runBlocking {
        database(schemaOf(Holdings)) { db ->
            assertEquals(1L, holding(1, "BTC", "a").onConflict(Holdings.owner, Holdings.reference).doNothing().runOn(db))
            assertEquals(1L, holding(1, "ETH", "b").onConflict(Holdings.owner, Holdings.reference).doNothing().runOn(db))
            val original = holding(1, "SOL", "c", reference = "external").returning().one().runOn(db)
            assertEquals(0L, holding(1, "NEW", "d", reference = "external")
                .onConflict(Holdings.owner, Holdings.reference).doNothing().runOn(db))
            val returned = holding(1, "NEW", "d", 7, "external").onConflict(Holdings.reference, Holdings.owner)
                .doUpdate { it[Holdings.quantity] = incoming(Holdings.quantity) }.returning().one().runOn(db)
            assertEquals(original.copy(quantity = 7), returned)
            assertEquals(3, Holdings.select().runOn(db).size)
        }
    }

    @Test
    fun `composite conflict batches and explicit transactions remain atomic`() = runBlocking {
        database(schemaOf(Balances)) { db ->
            balance(1, "BTC", 10).runOn(db)
            val result = batch(listOf("BTC", "ETH")) { asset ->
                balance(1, asset, 2).onConflict(Balances.owner, Balances.asset).doNothing()
            }.runOn(db)
            assertEquals(listOf(BatchCount.Known(0), BatchCount.Known(1)), result.counts)
            val updates = batch(listOf("BTC", "ETH")) { asset ->
                balance(1, asset, 3).onConflict(Balances.owner, Balances.asset).doUpdate {
                    it[Balances.quantity] = Balances.quantity + incoming(Balances.quantity)
                }
            }.runOn(db)
            assertEquals(List(2) { BatchCount.Known(1) }, updates.counts)
            assertFailsWith<IllegalStateException> {
                db.transaction { tx ->
                    balance(1, "BTC", 999).onConflict(Balances.owner, Balances.asset)
                        .doUpdate { it[Balances.quantity] = incoming(Balances.quantity) }.runOn(tx)
                    balance(2, "SOL", 1).runOn(tx)
                    error("rollback")
                }
            }
            assertEquals(listOf(Balance(OwnerId(1), "BTC", 13), Balance(OwnerId(1), "ETH", 5)),
                Balances.select().orderBy { asset.asc() }.runOn(db))
            assertFailsWith<ConstraintViolation> { batch(listOf("NEW", "BTC")) { balance(1, it, 0) }.runOn(db) }
            assertEquals(2, Balances.select().runOn(db).size)
        }
    }

    @Test
    fun `two transactions resolve a composite unique conflict and retain concurrent increments`() = runBlocking {
        concurrentDatabase(schemaOf(Holdings)) { db ->
            assertEquals(listOf(0L, 1L), compositeRace(db) { tx, writer ->
                holding(1, "BTC", "writer-$writer").onConflict(Holdings.owner, Holdings.asset).doNothing().runOn(tx)
            }.sorted())
            assertEquals(listOf(1L, 1L), compositeRace(db) { tx, writer ->
                holding(1, "BTC", "update-$writer").onConflict(Holdings.owner, Holdings.asset).doUpdate {
                    it[Holdings.quantity] = Holdings.quantity + 1L
                }.runOn(tx)
            })
            assertEquals(2L, Holdings.select { quantity }.one().runOn(db))
            assertEquals(1, Holdings.select().runOn(db).size)
        }
    }
}

private suspend fun <T> compositeRace(database: Database, block: suspend (Database, Int) -> T): List<T> = withTimeout(15_000) {
    coroutineScope {
        val ready = List(2) { CompletableDeferred<Unit>() }
        val start = CompletableDeferred<Unit>()
        val tasks = ready.mapIndexed { writer, gate -> async {
            database.transaction { tx -> gate.complete(Unit); start.await(); block(tx, writer) }
        } }
        ready.forEach { it.await() }
        start.complete(Unit)
        tasks.awaitAll()
    }
}
