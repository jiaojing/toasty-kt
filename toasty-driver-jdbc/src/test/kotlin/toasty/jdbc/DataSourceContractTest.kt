package toasty.jdbc

import java.io.PrintWriter
import java.lang.reflect.Proxy
import java.sql.SQLException
import java.util.concurrent.CountDownLatch
import java.util.logging.Logger
import javax.sql.DataSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.core.*
import kotlin.test.*

private class RecordingSource : DataSource, AutoCloseable {
    var sourceClosed = false
    var auto = true
    var rollbackFailure: SQLException? = null
    var abortFailure: SQLException? = null
    var closeFailure: SQLException? = null
    var acquired: (() -> Unit)? = null
    val calls = mutableListOf<String>()
    private val session = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(java.sql.Connection::class.java)) { _, method, arguments ->
        when (method.name) {
            "getAutoCommit" -> auto
            "setAutoCommit" -> { auto = arguments!![0] as Boolean; calls += "auto=$auto"; Unit }
            "rollback" -> { calls += "rollback"; rollbackFailure?.let { throw it }; Unit }
            "commit" -> { calls += "commit"; Unit }
            "abort" -> { calls += "abort"; abortFailure?.let { throw it }; Unit }
            "close" -> { calls += "close"; closeFailure?.let { throw it }; Unit }
            else -> error("Unexpected JDBC call ${method.name}")
        }
    } as java.sql.Connection
    override fun getConnection(): java.sql.Connection { acquired?.invoke(); return session }
    override fun getConnection(username: String?, password: String?) = connection
    override fun close() { sourceClosed = true }
    override fun getLogWriter(): PrintWriter? = null
    override fun setLogWriter(out: PrintWriter?) = Unit
    override fun setLoginTimeout(seconds: Int) = Unit
    override fun getLoginTimeout(): Int = 0
    override fun getParentLogger(): Logger = Logger.getGlobal()
    override fun <T : Any?> unwrap(iface: Class<T>): T = throw SQLException("Not a wrapper")
    override fun isWrapperFor(iface: Class<*>): Boolean = false
}

private class TestConnector(source: DataSource) : JdbcConnector(source, TestDialect())
private class TestDialect : JdbcDialect {
    override val capabilities = Capabilities(transactions = true)
    override fun typeName(scalar: ScalarType) = scalar.name
    override fun column(column: ColumnDef) = error("No DDL expected")
    override fun validateSql(text: String, batch: Boolean) = Unit
    override fun classify(cause: SQLException): ToastyException = BackendFailure(cause)
}

class DataSourceContractTest {
    private val schema = DbSchema(emptyList())

    @Test
    fun `close rolls back and restores auto commit before returning the handle without closing its source`() = runBlocking {
        val source = RecordingSource()
        val connection = TestConnector(source).connect()
        connection.execute(schema, Operation.Transaction(TransactionAction.BEGIN))
        connection.close()
        connection.close()
        assertEquals(listOf("auto=false", "rollback", "auto=true", "close"), source.calls)
        assertFalse(source.sourceClosed)
    }

    @Test
    fun `rollback failure aborts rather than implicitly committing and retains all cleanup failures`() = runBlocking {
        val source = RecordingSource().apply {
            rollbackFailure = SQLException("rollback failed")
            abortFailure = SQLException("abort failed")
            closeFailure = SQLException("close failed")
        }
        val connection = TestConnector(source).connect()
        connection.execute(schema, Operation.Transaction(TransactionAction.BEGIN))
        val failure = assertFailsWith<BackendFailure> { connection.close() }
        // Coroutine stack-trace recovery may wrap a copied exception around the original.
        val causes = generateSequence<Throwable>(failure) { it.cause }.toList()
        assertTrue(causes.any { it === source.rollbackFailure })
        assertEquals(listOf("auto=false", "rollback", "abort", "close"), source.calls)
        val cleanup = causes.flatMap { it.suppressed.toList() }
        assertTrue(cleanup.any { it.cause === source.abortFailure })
        assertTrue(cleanup.any { it.cause === source.closeFailure })
        assertFalse(source.sourceClosed)
    }

    @Test
    fun `external non auto commit handles are rejected and closed without touching their transaction`() = runBlocking {
        val source = RecordingSource().apply { auto = false }
        assertFailsWith<InvalidTransaction> { TestConnector(source).connect() }
        assertEquals(listOf("close"), source.calls)
        assertFalse(source.sourceClosed)
    }

    @Test(timeout = 10_000)
    fun `cancellation during blocking acquisition returns the acquired JDBC handle`() = runBlocking {
        val source = RecordingSource()
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        source.acquired = { entered.complete(Unit); release.await() }
        coroutineScope {
            val job = launch { TestConnector(source).connect() }
            try { entered.await(); job.cancel() } finally { release.countDown() }
            job.cancelAndJoin()
        }
        assertEquals(listOf("close"), source.calls)
        assertFalse(source.sourceClosed)
    }
}
