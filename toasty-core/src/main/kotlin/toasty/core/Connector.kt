package toasty.core

data class Capabilities(
    val sql: Boolean = false,
    val transactions: Boolean = false,
    val insertReturning: Boolean = false,
    val updateReturning: Boolean = false,
    val deleteReturning: Boolean = false,
    val maxBindParameters: Int? = null,
    val rawSql: Boolean = false,
    val batchWrites: Boolean = false,
    val targetedConflictIgnore: Boolean = false,
    val targetedConflictUpdate: Boolean = false,
) {
    init { require(maxBindParameters == null || maxBindParameters > 0) { "Binding budget must be positive" } }
    fun requireSupported(operation: Operation) {
        when (operation) {
            is Operation.BatchWrite -> {
                if (!batchWrites) throw UnsupportedFeature("batch writes")
                operation.batch.statements.forEach(::requireSupported)
            }
            is Operation.RawSql -> if (!sql || !rawSql) throw UnsupportedFeature("raw SQL")
            is Operation.Transaction -> if (!transactions) throw UnsupportedFeature("transactions")
            is Operation.QuerySql -> {
                if (!sql) throw UnsupportedFeature("SQL")
                val stmt = operation.statement
                if (stmt is Statement.Insert) {
                    when (stmt.conflict?.action) {
                        null -> Unit
                        ConflictAction.DoNothing -> if (!targetedConflictIgnore) throw UnsupportedFeature("targeted conflict ignore")
                        is ConflictAction.Update -> if (!targetedConflictUpdate) throw UnsupportedFeature("targeted conflict update")
                    }
                }
                if (stmt.returningColumns().isNotEmpty()) {
                    val supported = when (stmt) {
                        is Statement.Select -> true
                        is Statement.Insert -> insertReturning
                        is Statement.Update -> updateReturning
                        is Statement.Delete -> deleteReturning
                    }
                    if (!supported) throw UnsupportedFeature("${stmt::class.simpleName} RETURNING")
                }
            }
        }
    }
}

sealed interface Operation {
    data class QuerySql(val statement: Statement) : Operation
    data class RawSql(val statement: toasty.core.RawSql) : Operation
    data class Transaction(val action: TransactionAction) : Operation
    data class BatchWrite(val batch: WriteBatch) : Operation
}

enum class TransactionAction { BEGIN, COMMIT, ROLLBACK }

/** A backend factory. Implementations publish the capabilities of their actual configuration. */
interface Connector {
    val capabilities: Capabilities
    fun preview(schema: DbSchema, operation: Operation): SqlPreview = throw UnsupportedFeature("SQL preview")
    suspend fun connect(): Connection
}

/** A live session. execute and close must be serialized by its implementation. */
interface Connection {
    suspend fun execute(schema: DbSchema, operation: Operation): ExecResponse
    suspend fun close()
}
