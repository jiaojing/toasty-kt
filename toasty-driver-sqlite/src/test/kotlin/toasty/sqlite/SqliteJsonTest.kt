package toasty.sqlite

import java.nio.file.Files
import toasty.Database
import toasty.core.DbSchema
import toasty.testing.JsonDriverContract

class SqliteJsonTest : JsonDriverContract() {
    override suspend fun database(schema: DbSchema, block: suspend (Database) -> Unit) {
        val path = Files.createTempFile("toasty-json-", ".db")
        try {
            val connector = SqliteConnector(path)
            connector.createSchema(schema)
            block(Database(schema, connector))
        } finally { Files.deleteIfExists(path) }
    }
}
