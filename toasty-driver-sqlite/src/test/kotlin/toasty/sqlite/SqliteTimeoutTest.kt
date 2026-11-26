package toasty.sqlite

import java.nio.file.Files
import java.sql.SQLException
import javax.sql.DataSource
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.sqlite.SQLiteConnection
import org.sqlite.SQLiteDataSource
import toasty.core.*
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private class TrackingSource(private val delegate: SQLiteDataSource) : DataSource by delegate {
    lateinit var borrowed: SQLiteConnection
    override fun getConnection(): java.sql.Connection = delegate.connection.also { borrowed = it as SQLiteConnection }
}

class SqliteTimeoutTest {
    @Test(timeout = 15_000)
    fun `query timeout bounds SQLite lock waiting and restores the caller busy timeout`() = runBlocking {
        val file = Files.createTempFile("toasty-timeout-", ".db")
        try {
            val source = SQLiteDataSource().apply {
                url = "jdbc:sqlite:${file.toAbsolutePath()}"
                setBusyTimeout(5000)
            }
            source.connection.use { writer ->
                writer.createStatement().use { it.execute("CREATE TABLE items (id INTEGER)") }
                writer.autoCommit = false
                writer.createStatement().use { it.execute("INSERT INTO items VALUES (1)") }
                val tracking = TrackingSource(source)
                val connection = SqliteConnector(tracking, queryTimeout = 1.seconds).connect()
                val schema = DbSchema(emptyList())
                val insert = Operation.RawSql(RawSql("INSERT INTO items VALUES (2)"))
                try {
                    val started = TimeSource.Monotonic.markNow()
                    val failure = assertFailsWith<BackendFailure> { connection.execute(schema, insert) }
                    assertTrue(started.elapsedNow() < 4.seconds, "The one-second query timeout must take precedence over the five-second busy timeout")
                    assertTrue(generateSequence<Throwable>(failure) { it.cause }.any { it is SQLException && it.errorCode and 0xff == 5 })
                    assertEquals(5000, tracking.borrowed.busyTimeout)
                    writer.rollback()
                    assertEquals(ExecResponse.Affected(1), connection.execute(schema, insert))
                    assertEquals(5000, tracking.borrowed.busyTimeout)
                } finally { connection.close() }
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test
    fun `SQLite rejects query timeouts which overflow its driver millisecond conversion`() {
        val source = SQLiteDataSource()
        SqliteConnector(source, queryTimeout = (Int.MAX_VALUE / 1000).seconds)
        assertFailsWith<IllegalArgumentException> { SqliteConnector(source, queryTimeout = (Int.MAX_VALUE / 1000 + 1).seconds) }
    }
}
