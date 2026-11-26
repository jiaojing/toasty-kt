package toasty.core

/** Only non-returning writes may enter a batch. SQL shape is checked by the backend before execution. */
class WriteBatch(statements: List<Operation>) {
    val statements = statements.toList()
    init {
        this.statements.forEach { operation ->
            when (operation) {
                is Operation.QuerySql -> if (operation.statement is Statement.Select || operation.statement.returningColumns().isNotEmpty()) {
                    throw InvalidStatement("A write batch cannot contain reads or RETURNING")
                }
                is Operation.RawSql -> if (operation.statement.returning != null) throw InvalidStatement("A write batch cannot contain RETURNING")
                else -> throw InvalidStatement("A write batch requires ordinary write statements")
            }
        }
    }
}

sealed interface BatchCount {
    data class Known(val value: Long) : BatchCount {
        init { require(value >= 0) }
    }
    data object Unknown : BatchCount
}

/** One count per input, in input order. Unknown is successful execution without a known row count. */
class BatchResult(counts: List<BatchCount>) {
    val counts = counts.toList()
}
