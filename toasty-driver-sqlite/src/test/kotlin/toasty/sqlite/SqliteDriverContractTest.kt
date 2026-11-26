package toasty.sqlite

import java.nio.file.Files
import org.sqlite.SQLiteDataSource
import toasty.Database
import toasty.core.DbSchema
import toasty.testing.SqlDriverContract

class SqliteDriverContractTest : SqlDriverContract() {
    override suspend fun database(schema: DbSchema, block: suspend (Database) -> Unit) {
        val path = Files.createTempFile("toasty-datasource-", ".db")
        try {
            val source = SQLiteDataSource().apply { url = "jdbc:sqlite:${path.toAbsolutePath()}" }
            val connector = SqliteConnector(source)
            connector.createSchema(schema)
            block(Database(schema, connector))
        } finally { Files.deleteIfExists(path) }
    }
}
