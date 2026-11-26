package toasty.postgres

import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.Database
import toasty.core.*
import toasty.model.*
import toasty.sql.sql
import toasty.testing.JsonDriverContract
import kotlin.test.*

class PostgresJsonTest : JsonDriverContract() {
    override suspend fun database(schema: DbSchema, block: suspend (Database) -> Unit) {
        postgres(rewriteBatches = true) { pool ->
            val connector = PostgresConnector(pool)
            connector.createSchema(schema)
            block(Database(schema, connector))
            pool.connection.use { assertTrue(it.autoCommit) }
        }
    }

    @Test
    fun `native json and jsonb preserve typed binding and reject accidental TEXT coercion`() = runBlocking {
        postgres { pool ->
            val db = Database(PostgresConnector(pool))
            assertEquals("null", sql("SELECT 'null'::json").rows(JsonCodec).one().runOn(db))
            assertEquals("null", sql("SELECT 'null'::jsonb").rows(JsonCodec).one().runOn(db))
            assertNull(sql("SELECT NULL::json").rows(JsonCodec.nullable()).one().runOn(db))
            assertFailsWith<InvalidResult> { sql("SELECT NULL::json").rows(JsonCodec).one().runOn(db) }
            assertFailsWith<InvalidResult> { sql("SELECT 'null'::text").rows(JsonCodec).one().runOn(db) }
            assertFailsWith<InvalidResult> { sql("SELECT NULL::text").rows(JsonCodec.nullable()).one().runOn(db) }
            assertFailsWith<InvalidResult> { sql("SELECT 'null'::jsonb").rows(StringCodec).one().runOn(db) }
            pool.connection.use { connection ->
                connection.createStatement().use { it.execute("CREATE TABLE json_legacy (payload JSON)") }
            }
            sql("INSERT INTO json_legacy VALUES (?)").bind("{\"a\":1}", JsonCodec).runOn(db)
            assertTrue(sql("SELECT payload::jsonb @> ? FROM json_legacy").bind("{\"a\":1}", JsonCodec).rows(BooleanCodec).one().runOn(db))
            assertEquals("jsonb", sql("SELECT pg_typeof(?)::text").bind("{}", JsonCodec).rows(StringCodec).one().runOn(db))
            assertFailsWith<BackendFailure> { sql("SELECT ?").bind("not JSON", JsonCodec).rows(JsonCodec).one().runOn(db) }
            assertEquals("true", sql("SELECT ?").bind("true", JsonCodec).rows(JsonCodec).one().runOn(db))
        }
    }
}
