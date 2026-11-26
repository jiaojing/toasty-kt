package toasty

import toasty.core.Connector
import toasty.core.DbSchema
import toasty.core.InvalidTransaction
import toasty.model.Command
import toasty.core.SqlPreview
import toasty.runtime.Db
import toasty.runtime.Executor

/** The execution boundary used by DAOs. Transaction handles have the same public type. */
class Database internal constructor(private val executor: Executor, private val owner: Db? = null) {
    constructor(schema: DbSchema, connector: Connector) : this(Db(schema, connector))
    constructor(connector: Connector) : this(Db(connector))
    private constructor(db: Db) : this(db, db)

    suspend fun <R> run(command: Command<R>): R = command.run(executor)
    fun preview(command: Command<*>): SqlPreview = command.preview(executor)

    suspend fun <R> transaction(block: suspend (Database) -> R): R =
        (owner ?: throw InvalidTransaction("Nested transactions are not supported"))
            .transaction { block(Database(it)) }
}
