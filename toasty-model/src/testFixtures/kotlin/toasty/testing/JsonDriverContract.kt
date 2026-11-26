package toasty.testing

import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.Database
import toasty.core.*
import toasty.model.*
import toasty.sql.sql
import kotlin.test.*

private data class Document(val id: Long, val body: String, val optional: String?, val text: String)
private object Documents : Table<Document>("contract_documents") {
    val id = long("id", key = true)
    val body = column("body", JsonCodec)
    val optional = column("optional", JsonCodec).nullable()
    val text = string("text_value")
    override fun decode(row: Row<Document>) = Document(row[id], row[body], row[optional], row[text])
}
private fun document(id: Long, body: String, optional: String? = null) = Documents.insert {
    it[Documents.id] = id; it[Documents.body] = body; it[Documents.optional] = optional; it[text] = "  null  "
}

private data class JsonView(val body: String, val optional: String?)
private val JsonViewMapping = mapping<JsonView> {
    val body = column("payload", JsonCodec)
    val optional = column("maybe", JsonCodec).nullable()
    columns(body, optional).mapTo(::JsonView)
}

/** Logical JSON storage across native PostgreSQL JSONB and explicitly checked SQLite TEXT. */
abstract class JsonDriverContract {
    protected abstract suspend fun database(schema: DbSchema, block: suspend (Database) -> Unit)

    @Test
    fun `JSON null SQL NULL and JSON string null keep their distinct storage values`() = runBlocking {
        database(schemaOf(Documents)) { db ->
            assertEquals(Document(1, "null", null, "  null  "), document(1, "null").returning().one().runOn(db))
            document(2, "\"null\"", "null").runOn(db)
            assertEquals(listOf(Document(1, "null", null, "  null  "), Document(2, "\"null\"", "null", "  null  ")),
                Documents.select().orderBy { id.asc() }.runOn(db))
            assertEquals(listOf(1L), Documents.where { optional.isNull() }.select { id }.runOn(db))
            assertEquals(listOf(2L), Documents.where { optional.isNotNull() }.select { id }.runOn(db))
            assertTrue(sql("SELECT ? IS NULL").bind(null, JsonCodec.nullable()).rows(BooleanCodec).one().runOn(db))
            assertFalse(sql("SELECT ? IS NULL").bind("null", JsonCodec).rows(BooleanCodec).one().runOn(db))
            assertEquals("\"null\"", sql("SELECT ?").bind("\"null\"", JsonCodec).rows(JsonCodec).one().runOn(db))
            assertEquals(JsonView("\"null\"", "null"), sql("SELECT optional AS maybe, body AS payload FROM contract_documents WHERE id = ?")
                .bind(2L).rows(JsonViewMapping).one().runOn(db))
        }
    }

    @Test
    fun `JSON batches bind typed values and malformed JSON rolls back the enclosing transaction`() = runBlocking {
        database(schemaOf(Documents)) { db ->
            assertEquals(2, batch(listOf(1L, 2L)) { document(it, "true") }.runOn(db).counts.size)
            assertFailsWith<ToastyException> {
                db.transaction { tx ->
                    document(3, "false").runOn(tx)
                    document(4, "not JSON").runOn(tx)
                }
            }
            assertEquals(listOf(1L, 2L), Documents.select { id }.orderBy { id.asc() }.runOn(db))
            assertEquals("false", document(5, "false").returning(Documents.body).one().runOn(db))
        }
    }
}
