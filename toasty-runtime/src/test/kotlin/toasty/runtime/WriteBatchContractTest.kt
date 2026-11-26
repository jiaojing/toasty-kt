package toasty.runtime

import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.core.*
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WriteBatchContractTest {
    @Test
    fun `invalid backend batch responses roll back before commit and close the session`() = runBlocking {
        for (response in listOf(ExecResponse.Affected(1), ExecResponse.Batch(BatchResult(emptyList())))) {
            val actions = mutableListOf<TransactionAction>()
            var closed = 0
            val connector = object : Connector {
                override val capabilities = Capabilities(sql = true, rawSql = true, transactions = true, batchWrites = true)
                override fun preview(schema: DbSchema, operation: Operation) = SqlPreview("INSERT INTO t DEFAULT VALUES", listOf(emptyList()))
                override suspend fun connect(): Connection = object : Connection {
                    override suspend fun execute(schema: DbSchema, operation: Operation): ExecResponse = when (operation) {
                        is Operation.Transaction -> { actions += operation.action; ExecResponse.Completed }
                        is Operation.BatchWrite -> response
                        else -> error("Unexpected operation")
                    }
                    override suspend fun close() { closed++ }
                }
            }
            val batch = WriteBatch(listOf(Operation.RawSql(RawSql("INSERT INTO t DEFAULT VALUES"))))
            assertFailsWith<InvalidResult> { Db(connector).execute(batch) }
            assertEquals(listOf(TransactionAction.BEGIN, TransactionAction.ROLLBACK), actions)
            assertEquals(1, closed)
        }
    }
}
