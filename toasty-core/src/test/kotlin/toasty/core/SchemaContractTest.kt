package toasty.core

import org.junit.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals

class SchemaContractTest {
    @Test
    fun `table key metadata snapshots inputs and normalizes single column flags`() {
        val table = TableId("keys")
        val a = ColumnId(table, "a")
        val b = ColumnId(table, "b")
        val c = ColumnId(table, "c")
        val columns = listOf(a, b, c).map { ColumnDef(it, ValueType(ScalarType.LONG)) }
        val primary = mutableListOf(a, b)
        val unique = mutableListOf(b, c)
        val keys = mutableListOf<List<ColumnId>>(unique)
        val definition = TableDef(table, columns, primary, keys)
        primary.clear(); unique.clear(); keys.clear()
        assertEquals(listOf(a, b), definition.primaryKey)
        assertEquals(listOf(listOf(b, c)), definition.uniqueKeys)
        assertTrue(definition.isUnique(listOf(b, a)))
        assertTrue(definition.isUnique(listOf(c, b)))
        assertFalse(definition.isUnique(listOf(a)))
        assertFalse(definition.isUnique(listOf(b, b)))
        assertTrue(definition.columns.none { it.primaryKey || it.unique })
        val single = TableDef(table, columns, listOf(a), listOf(listOf(b)))
        assertTrue(single.column(a).primaryKey)
        assertTrue(single.column(b).unique)
        val rebuilt = TableDef(table, single.columns, single.primaryKey, single.uniqueKeys)
        assertEquals(single.columns, rebuilt.columns)
        assertEquals(single.uniqueKeys, rebuilt.uniqueKeys)
    }

    @Test
    fun `invalid table keys reject duplicates unknown columns nullable components and composite auto increment`() {
        val table = TableId("keys")
        val a = ColumnId(table, "a")
        val b = ColumnId(table, "b")
        val columns = listOf(a, b).map { ColumnDef(it, ValueType(ScalarType.LONG)) }
        for (key in listOf(listOf(a, a), listOf(ColumnId(table, "missing")), listOf(ColumnId(TableId("other"), "a")))) {
            assertFailsWith<InvalidSchema> { TableDef(table, columns, primaryKey = key) }
            assertFailsWith<InvalidSchema> { TableDef(table, columns, uniqueKeys = listOf(key)) }
        }
        assertFailsWith<InvalidSchema> { TableDef(table, columns, uniqueKeys = listOf(emptyList())) }
        assertFailsWith<InvalidSchema> { TableDef(table, columns, uniqueKeys = listOf(listOf(a, b), listOf(b, a))) }
        assertFailsWith<InvalidSchema> { TableDef(table, columns.map { it.copy(primaryKey = true) }) }
        assertFailsWith<InvalidSchema> { TableDef(table, listOf(columns[0].copy(primaryKey = true), columns[1]), primaryKey = listOf(b)) }
        assertFailsWith<InvalidSchema> { TableDef(table, listOf(columns[0].copy(type = ValueType(ScalarType.LONG, true)), columns[1]), primaryKey = listOf(a, b)) }
        assertFailsWith<InvalidSchema> { TableDef(table, listOf(columns[0].copy(autoIncrement = true), columns[1]), primaryKey = listOf(a, b)) }
    }

    @Test
    fun `JSON transport text is distinct from SQL text and SQL NULL`() {
        val type = ValueType(ScalarType.JSON)
        assertTrue(type.accepts(Value.Json("null")))
        assertFalse(type.accepts(Value.Null))
        assertFalse(type.accepts(Value.Text("null")))
        assertTrue(type.copy(nullable = true).accepts(Value.Null))
        assertFailsWith<IllegalArgumentException> { TypedValue(type, Value.Text("{}")) }
        assertFailsWith<InvalidResult> { RowShape(listOf(type)).validate(listOf(Value.Text("{}"))) }
    }

    @Test
    fun `schema rejects nullable primary key and non-key auto increment`() {
        val table = TableId("users")
        val id = ColumnId(table, "id")
        assertFailsWith<InvalidSchema> {
            TableDef(table, listOf(ColumnDef(id, ValueType(ScalarType.LONG, nullable = true), primaryKey = true)))
        }
        assertFailsWith<InvalidSchema> {
            TableDef(table, listOf(ColumnDef(id, ValueType(ScalarType.LONG), autoIncrement = true)))
        }
    }

    @Test
    fun `connector result rejects NULL for a required field and invalid row width`() {
        val shape = RowShape(listOf(ValueType(ScalarType.LONG)))
        assertFailsWith<InvalidResult> { ExecResponse.Rows(shape, listOf(listOf(Value.Null))) }
        assertFailsWith<InvalidResult> { ExecResponse.Rows(shape, listOf(emptyList())) }
    }
}
