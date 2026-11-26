package toasty.model

import kotlinx.coroutines.runBlocking
import org.junit.Test
import toasty.Database
import toasty.core.*
import kotlin.test.*

private class ConstraintTable : Table<Long>("constraint_definitions") {
    val id = long("id", auto = true)
    val owner = long("owner")
    val code = string("code")
    val spare = string("spare")
    override var primaryKey: PrimaryKey? = PrimaryKey(id)
    init { unique(owner, code) }
    fun uniqueColumns(vararg fields: Path<Long, *>) = unique(*fields)
    fun uniqueColumn(field: Path<Long, String>) = field.unique()
    fun convert(field: Path<Long, String>) = field.transform(encode = { value: Int -> value.toString() }, decode = String::toInt)
    fun optional(field: Path<Long, String>) = field.nullable()
    override fun decode(row: Row<Long>) = row[id]
}

class TableConstraintTest {
    @Test
    fun `single column unique composes with nullable and transform and respects ownership and schema freeze`() {
        val table = ConstraintTable()
        val other = ConstraintTable()
        assertFailsWith<InvalidSchema> { table.uniqueColumn(other.spare) }
        val unique = table.uniqueColumn(table.spare)
        assertSame(unique, table.uniqueColumn(unique))
        val optional = table.optional(unique)
        assertTrue(table.definition.column(optional.column).unique)
        assertTrue(table.definition.column(optional.column).type.nullable)
        assertNull(optional.codec.decode(Value.Null))
        assertFailsWith<InvalidSchema> { table.uniqueColumn(unique) }
        assertFailsWith<InvalidSchema> { table.uniqueColumn(table.code) }
        val transformed = object : Table<String>("unique_modifiers") {
            val value = string("value").unique().transform(encode = { value: Int -> value.toString() }, decode = String::toInt)
                .nullable().unique()
            override fun decode(row: Row<String>) = row[value].toString()
        }
        assertEquals(listOf(listOf(transformed.value.column)), transformed.definition.uniqueKeys)
        assertEquals(Value.Text("7"), transformed.value.codec.encode(7))
        assertNull(transformed.value.codec.decode(Value.Null))
    }

    @Test
    fun `table constraints capture current owned columns and preserve a failed declaration`() {
        val table = ConstraintTable()
        val other = ConstraintTable()
        assertFailsWith<InvalidSchema> { table.PrimaryKey() }
        assertFailsWith<InvalidSchema> { table.PrimaryKey(table.spare, table.spare) }
        assertFailsWith<InvalidSchema> { table.PrimaryKey(other.spare) }
        assertFailsWith<InvalidSchema> { table.uniqueColumns() }
        assertFailsWith<InvalidSchema> { table.uniqueColumns(table.spare, table.spare) }
        assertFailsWith<InvalidSchema> { table.uniqueColumns(other.spare) }
        assertFailsWith<InvalidSchema> { table.uniqueColumns(table.code, table.owner) }
        assertFailsWith<InvalidSchema> { table.optional(table.code) }
        assertFailsWith<InvalidSchema> { table.convert(table.code) }
        val converted = table.convert(table.spare)
        table.uniqueColumns(converted)
        assertEquals(Value.Text("7"), converted.codec.encode(7))
        val schema = table.definition
        assertEquals(listOf(table.id.column), schema.primaryKey)
        assertEquals(listOf(listOf(table.owner.column, table.code.column), listOf(converted.column)), schema.uniqueKeys)
        assertTrue(schema.column(converted.column).unique)
        assertTrue(schema.column(table.id.column).primaryKey && schema.column(table.id.column).autoIncrement)
    }

    @Test
    fun `frozen schemas reject new constraints and primary keys from another definition`() {
        val table = ConstraintTable()
        val primary = table.primaryKey
        val schema = table.definition
        assertFailsWith<InvalidSchema> { table.uniqueColumns(table.spare) }
        table.primaryKey = table.PrimaryKey(table.owner, table.code)
        assertFailsWith<InvalidSchema> { table.definition }
        table.primaryKey = primary
        assertSame(schema, table.definition)
        table.primaryKey = ConstraintTable().primaryKey
        assertFailsWith<InvalidSchema> { table.definition }
        table.primaryKey = primary
        assertSame(schema, table.definition)
        val getter = object : Table<Long>("getter_key") {
            val id = long("id")
            override val primaryKey get() = PrimaryKey(id)
            override fun decode(row: Row<Long>) = row[id]
        }
        assertSame(getter.definition, getter.definition)
    }

    @Test
    fun `key metadata mismatches and incomplete conflict targets fail before connecting`() = runBlocking {
        var opened = 0
        val connector = object : Connector {
            override val capabilities = Capabilities(sql = true, targetedConflictIgnore = true)
            override suspend fun connect(): Connection { opened++; error("must not connect") }
        }
        val table = ConstraintTable()
        val definition = table.definition
        val missingUnique = TableDef(definition.id, definition.columns, definition.primaryKey)
        assertEquals(definition.columns, missingUnique.columns)
        assertFailsWith<InvalidSchema> { table.select().runOn(Database(DbSchema(listOf(missingUnique)), connector)) }
        val composite = object : Table<Long>("composite_definition") {
            val owner = long("owner")
            val code = string("code")
            override val primaryKey = PrimaryKey(owner, code)
            override fun decode(row: Row<Long>) = row[owner]
        }
        val missingPrimary = TableDef(composite.definition.id, composite.definition.columns)
        assertEquals(composite.definition.columns, missingPrimary.columns)
        assertFailsWith<InvalidSchema> { composite.select().runOn(Database(DbSchema(listOf(missingPrimary)), connector)) }
        val db = Database(schemaOf(composite), connector)
        val insert = composite.insert { it[owner] = 1L; it[code] = "dev" }
        assertFailsWith<InvalidStatement> { insert.onConflict().doNothing().runOn(db) }
        assertFailsWith<InvalidStatement> { insert.onConflict(composite.owner).doNothing().runOn(db) }
        assertFailsWith<InvalidStatement> { insert.onConflict(composite.owner, composite.owner).doNothing().runOn(db) }
        assertEquals(0, opened)
    }

    @Test
    fun `a component of a composite key is not an independently unique relation key`() {
        val table = object : Table<Long>("composite_relation") {
            val owner = long("owner")
            val code = string("code")
            override val primaryKey = PrimaryKey(owner, code)
            override fun decode(row: Row<Long>) = row[owner]
        }
        val query = table.select()
        val relation = hasMany(table.owner, query, table.owner)
        assertFailsWith<InvalidSchema> { query.include(relation) }
    }
}
