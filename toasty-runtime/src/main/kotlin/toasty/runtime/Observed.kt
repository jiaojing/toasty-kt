package toasty.runtime

import kotlinx.coroutines.CancellationException
import toasty.core.Connection
import toasty.core.Connector
import toasty.core.DbSchema
import toasty.core.ExecResponse
import toasty.core.Operation
import toasty.core.SqlPreview
import kotlin.time.Duration
import kotlin.time.TimeSource

/** A completed driver operation, not a transaction commit notification. No result rows are retained. */
data class SqlEvent(val sql: SqlPreview, val duration: Duration, val failure: Throwable?)

fun interface SqlObserver {
    fun completed(event: SqlEvent)
}

/** Optional instrumentation over the same sessions; ordinary observer failures do not fail SQL. */
fun Connector.observed(observer: SqlObserver): Connector = ObservedConnector(this, observer)

private class ObservedConnector(private val delegate: Connector, private val observer: SqlObserver) : Connector by delegate {
    override suspend fun connect(): Connection = ObservedConnection(delegate, delegate.connect(), observer)
}

private class ObservedConnection(
    private val connector: Connector,
    private val connection: Connection,
    private val observer: SqlObserver,
) : Connection by connection {
    override suspend fun execute(schema: DbSchema, operation: Operation): ExecResponse {
        if (operation is Operation.Transaction) return connection.execute(schema, operation)
        val sql = connector.preview(schema, operation)
        val started = TimeSource.Monotonic.markNow()
        var failure: Throwable? = null
        try { return connection.execute(schema, operation) }
        catch (cause: Throwable) { failure = cause; throw cause }
        finally {
            try { observer.completed(SqlEvent(sql, started.elapsedNow(), failure)) }
            catch (callback: Throwable) {
                if (failure != null) {
                    if (callback !== failure) failure.addSuppressed(callback)
                } else if (callback is CancellationException || callback !is Exception) throw callback
            }
        }
    }
}
