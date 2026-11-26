package toasty.postgres

import toasty.Database
import toasty.core.DbSchema
import toasty.testing.SqlDriverContract
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PostgresDriverContractTest : SqlDriverContract() {
    override suspend fun concurrentDatabase(schema: DbSchema, block: suspend (Database) -> Unit) {
        postgres(poolSize = 2) { pool ->
            val connector = PostgresConnector(pool)
            connector.createSchema(schema)
            block(Database(schema, connector))
        }
    }

    override suspend fun database(schema: DbSchema, block: suspend (Database) -> Unit) {
        postgres { pool ->
            val connector = PostgresConnector(pool)
            connector.createSchema(schema)
            block(Database(schema, connector))
            assertFalse(pool.isClosed)
            pool.connection.use { assertTrue(it.autoCommit) }
        }
    }
}
