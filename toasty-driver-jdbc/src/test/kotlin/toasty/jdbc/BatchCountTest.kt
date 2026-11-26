package toasty.jdbc

import org.junit.Test
import toasty.core.BatchCount
import toasty.core.InvalidResult
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BatchCountTest {
    @Test
    fun `JDBC unknown success is distinct from zero and failed or missing counts are rejected`() {
        assertEquals(listOf(BatchCount.Known(2), BatchCount.Unknown, BatchCount.Known(0)),
            readBatchCounts(longArrayOf(2, java.sql.Statement.SUCCESS_NO_INFO.toLong(), 0), 3).counts)
        for (count in listOf(-1L, java.sql.Statement.EXECUTE_FAILED.toLong())) {
            assertFailsWith<InvalidResult> { readBatchCounts(longArrayOf(count), 1) }
        }
        assertFailsWith<InvalidResult> { readBatchCounts(longArrayOf(1), 2) }
    }
}
