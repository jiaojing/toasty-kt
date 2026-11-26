package toasty.postgres

import java.sql.SQLException
import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.Database
import toasty.core.*
import toasty.model.*
import toasty.runtime.SqlEvent
import toasty.runtime.observed
import toasty.sql.sql
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class PostgresTimeoutTest {
    @Test(timeout = 30_000)
    fun `query timeout cancels real execution and forces rollback before the pooled connection is reused`() = runBlocking {
        postgres { pool ->
            val connector = PostgresConnector(pool, queryTimeout = 1.seconds)
            val events = mutableListOf<SqlEvent>()
            val db = Database(connector.observed(events::add))
            val slow = sql("SELECT 1::bigint FROM pg_sleep(5)").rows(LongCodec).one()
            val failure = assertFailsWith<StatementCancelled> { slow.runOn(db) }
            assertTrue(generateSequence<Throwable>(failure) { it.cause }.any { it is SQLException && it.sqlState == "57014" })
            assertTrue(events.last().failure is StatementCancelled)
            assertEquals(2L, sql("SELECT 2::bigint").rows(LongCodec).one().runOn(db))
            pool.connection.use { connection ->
                connection.createStatement().use { it.execute("CREATE TABLE timeout_writes (id BIGINT PRIMARY KEY)") }
            }
            assertFailsWith<InvalidTransaction> {
                db.transaction { tx ->
                    sql("INSERT INTO timeout_writes VALUES (1)").runOn(tx)
                    assertFailsWith<StatementCancelled> { slow.runOn(tx) }
                    assertFailsWith<InvalidTransaction> { sql("SELECT 2::bigint").rows(LongCodec).one().runOn(tx) }
                }
            }
            assertEquals(0L, sql("SELECT COUNT(*) FROM timeout_writes").rows(LongCodec).one().runOn(db))
            assertFailsWith<StatementCancelled> {
                batch(listOf(0L, 5L)) { seconds ->
                    sql("INSERT INTO timeout_writes SELECT ? FROM pg_sleep(?)").bind(seconds).bind(seconds)
                }.runOn(db)
            }
            assertEquals(0L, sql("SELECT COUNT(*) FROM timeout_writes").rows(LongCodec).one().runOn(db))
            assertFalse(pool.isClosed)
            pool.connection.use { assertTrue(it.autoCommit) }
        }
    }
}
