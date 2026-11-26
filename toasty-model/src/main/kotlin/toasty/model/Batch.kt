package toasty.model

import toasty.core.BatchResult
import toasty.core.ExecResponse
import toasty.core.InvalidResult
import toasty.core.Operation
import toasty.core.WriteBatch
import toasty.runtime.Executor

/** Constructs one batch of ordinary writes. All rows must compile to the same SQL shape. */
fun <T> batch(items: Iterable<T>, block: (T) -> Command<Long>): Command<BatchResult> {
    return BatchCommand(items.map(block))
}

private class BatchCommand(private val commands: List<Command<Long>>) : Command<BatchResult>() {
    override fun operation(executor: Executor): Operation.BatchWrite =
        Operation.BatchWrite(WriteBatch(commands.map { it.operation(executor) }))

    override suspend fun run(executor: Executor): BatchResult =
        (executor.execute(operation(executor).batch) as? ExecResponse.Batch)?.result
            ?: throw InvalidResult("Expected batch write counts")
}
