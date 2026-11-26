package toasty.jdbc

import toasty.core.BatchCount
import toasty.core.BatchResult
import toasty.core.InvalidResult

internal fun readBatchCounts(counts: LongArray, expected: Int): BatchResult {
    if (counts.size != expected) throw InvalidResult("Batch result count does not match input rows")
    return BatchResult(counts.map { count ->
        when {
            count >= 0 -> BatchCount.Known(count)
            count == java.sql.Statement.SUCCESS_NO_INFO.toLong() -> BatchCount.Unknown
            else -> throw InvalidResult("Batch returned a failed or invalid update count")
        }
    })
}
