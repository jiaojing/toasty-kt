package toasty.model

import org.junit.Test
import toasty.core.InvalidSchema
import toasty.core.InvalidStatement
import toasty.core.Value
import kotlin.test.*

private class EditableTable(tableName: String = "nullable_declarations") : Table<Long>(tableName) {
    val id = long("id", key = true, auto = true)
    val name = string("name", unique = true)
    fun optionalName(): Path<Long, String?> = name.nullable()
    fun optionalId() = id.nullable()
    fun optional(field: Path<Long, String>) = field.nullable()
    override fun decode(row: Row<Long>) = row[id]
}

private class EditableLayout : Columns<EditableLayout>() {
    val name = string("name")
    fun optionalName(): Field<EditableLayout, String?> = name.nullable()
    fun add() = int("count")
}

class NullableDeclarationTest {
    @Test
    fun `nullable replaces one physical declaration while preserving order and constraints and invalidating old handles`() {
        val table = EditableTable()
        val optional = table.optionalName()
        val columns = table.definition.columns
        assertEquals(listOf("id", "name"), columns.map { it.id.name })
        assertTrue(columns[0].primaryKey && columns[0].autoIncrement)
        assertFalse(columns[0].type.nullable)
        assertTrue(columns[1].unique && columns[1].type.nullable)
        assertNull(rowMapper(optional) { it[optional] }.decode(listOf(Value.Null)))
        assertFailsWith<InvalidSchema> { table.name eq "stale" }
        assertFailsWith<InvalidSchema> { table.name.asc() }
        assertFailsWith<InvalidSchema> { rowMapper(table.name) { it[table.name] } }
        assertFailsWith<InvalidSchema> { table.optionalName() }
    }

    @Test
    fun `schema and projection snapshots prevent later nullability changes`() {
        val freeze: List<(EditableTable) -> Unit> = listOf(
            { it.definition },
            { it.select() },
            { rowMapper(it.name) { row -> row[it.name] } },
            { it.name.map(String::length) },
            { it.name.alias("label") },
            { it.name.min() },
            { it.name.count() },
        )
        for (use in freeze) {
            val table = EditableTable()
            use(table)
            assertFailsWith<InvalidSchema> { table.optionalName() }
            assertFalse(table.definition.columns.last().type.nullable)
        }
    }

    @Test
    fun `invalid key and foreign owner changes leave both declarations intact`() {
        val table = EditableTable()
        val other = EditableTable() // Same model and SQL table name still does not confer declaration ownership.
        assertFailsWith<InvalidSchema> { table.optional(other.name) }
        assertFailsWith<InvalidSchema> { table.optionalId() }
        val optional = table.optionalName()
        assertNull(rowMapper(optional) { it[optional] }.decode(listOf(Value.Null)))
        assertFalse(table.definition.columns.first().type.nullable)
        assertFalse(other.definition.columns.last().type.nullable)
    }

    @Test
    fun `queries reject fields from a different instance of the same table`() {
        val table = EditableTable()
        val other = EditableTable()
        assertFailsWith<InvalidStatement> { table.where { other.name eq "foreign" } }
        assertFailsWith<InvalidStatement> { table.select(other.name) }
        assertFailsWith<InvalidStatement> { table.insert { it[other.name] = "foreign" } }
    }

    @Test
    fun `rejected foreign projections leave their field declarations editable`() {
        val table = EditableTable()
        val attempts: List<(EditableTable) -> Unit> = listOf(
            { table.select(it.name) },
            { other -> table.select { other.name } },
            { table.select(it.id, it.name) },
            { other -> table.select(other.name) { row -> row[other.name] } },
            { other -> table.insert { it[name] = "local" }.returning(other.id, other.name) },
        )
        for (attempt in attempts) {
            val other = EditableTable("foreign_declarations")
            assertFailsWith<InvalidStatement> { attempt(other) }
            other.optionalName()
            assertTrue(other.definition.columns.last().type.nullable)
        }
    }

    @Test
    fun `logical layouts share nullable syntax and partial projections freeze only the used fields`() {
        val layout = EditableLayout()
        val optional = layout.optionalName()
        val mapper = layout.mapper { it[optional] }
        assertEquals(listOf(optional), mapper.columns)
        assertNull(mapper.decode(listOf(Value.Null)))
        assertEquals("Alice", mapper.decode(listOf(Value.Text("Alice"))))
        val used = EditableLayout()
        rowMapper(used.name) { it[used.name] }
        assertFailsWith<InvalidSchema> { used.optionalName() }
        val count = used.add()
        assertEquals(2, rowMapper(count) { it[count] }.decode(listOf(Value.Int64(2))))
    }
}
