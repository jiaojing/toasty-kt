package toasty.runtime

import toasty.core.Connection
import toasty.core.Connector
import toasty.core.DbSchema
import toasty.core.ExecResponse
import toasty.core.InvalidTransaction
import toasty.core.InvalidResult
import toasty.core.Operation
import toasty.core.RawSql
import toasty.core.Statement
import toasty.core.TransactionAction
import toasty.core.UnsupportedFeature
import toasty.core.WriteBatch
import toasty.core.BatchResult
import toasty.core.SqlPreview
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** A database or transaction capable of executing a storage statement. */
interface Executor {
    val schema: DbSchema
    suspend fun execute(statement: Statement): ExecResponse
    suspend fun execute(statement: RawSql): ExecResponse = throw UnsupportedFeature("raw SQL in this executor")
    suspend fun execute(plan: BatchReadPlan): BatchReadResponse = throw UnsupportedFeature("batch reads in this executor")
    suspend fun execute(batch: WriteBatch): ExecResponse = throw UnsupportedFeature("batch writes in this executor")
    fun preview(operation: Operation): SqlPreview = throw UnsupportedFeature("SQL preview in this executor")
}

/** Explicit database handle. Each standalone execution owns one short-lived session. */
class Db(override val schema: DbSchema, private val connector: Connector) : Executor {
    constructor(connector: Connector) : this(DbSchema(emptyList()), connector)

    private val planner = Planner(schema, connector.capabilities)

    override fun preview(operation: Operation): SqlPreview = connector.preview(schema, planner.plan(operation))

    override suspend fun execute(batch: WriteBatch): ExecResponse {
        checkContext()
        currentCoroutineContext().ensureActive()
        if (batch.statements.isEmpty()) return ExecResponse.Batch(BatchResult(emptyList()))
        connector.preview(schema, planner.plan(batch)) // Shape/ability failures occur before opening a transaction.
        return transaction { it.execute(batch) }
    }

    override suspend fun execute(statement: Statement): ExecResponse {
        checkContext()
        val plan = planner.plan(statement)
        return withConnection { it.execute(schema, plan.operation) }
    }

    override suspend fun execute(statement: RawSql): ExecResponse {
        checkContext()
        val operation = planner.plan(statement)
        return withConnection { it.execute(schema, operation) }
    }

    private suspend fun checkContext() {
        if (currentCoroutineContext()[TransactionContext]?.db === this) {
            throw InvalidTransaction("Use the transaction handle inside this database's transaction")
        }
    }

    override suspend fun execute(plan: BatchReadPlan): BatchReadResponse {
        val compiled = planner.plan(plan)
        return transaction { it.execute(compiled) }
    }

    suspend fun <T> transaction(block: suspend (Transaction) -> T): T {
        if (currentCoroutineContext()[TransactionContext] != null) {
            throw InvalidTransaction("Nested transactions are not supported")
        }
        connector.capabilities.requireSupported(Operation.Transaction(TransactionAction.BEGIN))
        return withConnection { connection ->
            val tx = Transaction(schema, planner, connector, connection)
            var begun = false
            try {
                connection.execute(schema, Operation.Transaction(TransactionAction.BEGIN))
                begun = true
                val result = withContext(TransactionContext(this, tx)) { block(tx) }
                currentCoroutineContext().ensureActive()
                tx.finish(TransactionAction.COMMIT)
                begun = false
                result
            } catch (failure: Throwable) {
                if (begun) {
                    try {
                        withContext(NonCancellable) { tx.finish(TransactionAction.ROLLBACK) }
                    } catch (cleanup: Throwable) {
                        if (cleanup !== failure) failure.addSuppressed(cleanup)
                    }
                }
                throw failure
            } finally {
                tx.invalidate()
            }
        }
    }

    private suspend fun <T> withConnection(block: suspend (Connection) -> T): T {
        currentCoroutineContext().ensureActive()
        val connection = connector.connect()
        var failure: Throwable? = null
        try {
            currentCoroutineContext().ensureActive()
            return block(connection)
        } catch (cause: Throwable) {
            failure = cause
            throw cause
        } finally {
            try {
                withContext(NonCancellable) { connection.close() }
            } catch (cleanup: Throwable) {
                if (failure == null) throw cleanup
                if (cleanup !== failure) failure.addSuppressed(cleanup)
            }
        }
    }
}

/** Valid only within its structured transaction block; it never owns a separate connection. */
class Transaction internal constructor(
    override val schema: DbSchema,
    private val planner: Planner,
    private val connector: Connector,
    private val connection: Connection,
) : Executor {
    private val gate = Mutex()
    @Volatile private var active = true
    private var rollbackOnly = false

    override fun preview(operation: Operation): SqlPreview {
        if (!active) throw InvalidTransaction("Transaction scope has ended")
        return connector.preview(schema, planner.plan(operation))
    }

    override suspend fun execute(batch: WriteBatch): ExecResponse = guarded {
        if (batch.statements.isEmpty()) return@guarded ExecResponse.Batch(BatchResult(emptyList()))
        val operation = planner.plan(batch)
        connector.preview(schema, operation)
        try {
            val response = connection.execute(schema, operation) as? ExecResponse.Batch
                ?: throw InvalidResult("Expected batch write counts")
            if (response.result.counts.size != batch.statements.size) throw InvalidResult("Batch result count does not match input rows")
            response
        }
        catch (failure: Throwable) { rollbackOnly = true; throw failure }
    }

    override suspend fun execute(statement: Statement): ExecResponse = guarded {
        connection.execute(schema, planner.plan(statement).operation)
    }

    override suspend fun execute(statement: RawSql): ExecResponse = guarded {
        connection.execute(schema, planner.plan(statement))
    }

    override suspend fun execute(plan: BatchReadPlan): BatchReadResponse = guarded {
        planner.plan(plan).execute(schema, connection)
    }

    internal suspend fun execute(plan: BatchExecutionPlan): BatchReadResponse = guarded {
        plan.execute(schema, connection)
    }

    private suspend fun <T> guarded(block: suspend () -> T): T {
        if (currentCoroutineContext()[TransactionContext]?.transaction !== this) {
            throw InvalidTransaction("Transaction used outside its owning context")
        }
        if (!gate.tryLock()) throw InvalidTransaction("Concurrent transaction operations are not supported")
        try {
            if (!active) throw InvalidTransaction("Transaction scope has ended")
            if (rollbackOnly) throw InvalidTransaction("Transaction must roll back after a failed write batch")
            currentCoroutineContext().ensureActive()
            return block()
        } finally {
            gate.unlock()
        }
    }

    internal suspend fun finish(action: TransactionAction) {
        if (!gate.tryLock()) throw InvalidTransaction("Transaction still has an operation in progress")
        try {
            if (!active) throw InvalidTransaction("Transaction scope has ended")
            if (action == TransactionAction.COMMIT && rollbackOnly) throw InvalidTransaction("Transaction must roll back after a failed write batch")
            connection.execute(schema, Operation.Transaction(action))
        } finally {
            gate.unlock()
        }
    }

    internal fun invalidate() { active = false }
}

private class TransactionContext(val db: Db, val transaction: Transaction) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<TransactionContext>
}
