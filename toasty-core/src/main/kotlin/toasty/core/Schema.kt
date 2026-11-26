package toasty.core

@JvmInline
value class TableId(val name: String) {
    init { require(name.isNotBlank() && '\u0000' !in name) { "Invalid table name" } }
}

data class ColumnId(val table: TableId, val name: String) {
    init { require(name.isNotBlank() && '\u0000' !in name) { "Invalid column name" } }
}

data class ColumnDef(
    val id: ColumnId,
    val type: ValueType,
    val primaryKey: Boolean = false,
    val autoIncrement: Boolean = false,
    val unique: Boolean = false,
)

class TableDef(
    val id: TableId,
    columns: List<ColumnDef>,
    primaryKey: List<ColumnId> = emptyList(),
    uniqueKeys: List<List<ColumnId>> = emptyList(),
) {
    val columns: List<ColumnDef>
    val primaryKey: List<ColumnId>
    val uniqueKeys: List<List<ColumnId>>

    init {
        fun check(condition: Boolean, message: String) {
            if (!condition) throw InvalidSchema(message)
        }
        check(columns.isNotEmpty(), "A table must contain columns")
        check(columns.all { it.id.table == id }, "Column belongs to another table")
        check(columns.map { it.id.name }.distinct().size == columns.size, "Duplicate column")
        val legacyKey = columns.filter { it.primaryKey }.map { it.id }
        check(legacyKey.size <= 1, "Declare composite primary keys at table level")
        check(primaryKey.isEmpty() || legacyKey.isEmpty() || primaryKey == legacyKey, "Conflicting primary key declarations")
        this.primaryKey = primaryKey.ifEmpty { legacyKey }.toList()
        val suppliedUnique = uniqueKeys.map { it.toList() }
        check(suppliedUnique.map { it.toSet() }.distinct().size == suppliedUnique.size, "Duplicate unique constraint")
        this.uniqueKeys = (columns.filter { it.unique }.map { listOf(it.id) } + suppliedUnique).distinctBy { it.toSet() }
        fun key(key: List<ColumnId>) {
            check(key.isNotEmpty(), "A key requires columns")
            check(key.distinct().size == key.size, "Duplicate key column")
            check(key.all { column -> columns.any { it.id == column } }, "Unknown key column")
        }
        if (this.primaryKey.isNotEmpty()) key(this.primaryKey)
        this.uniqueKeys.forEach(::key)
        columns.forEach {
            check(it.id !in this.primaryKey || !it.type.nullable, "Primary keys must be non-nullable")
            check(
                !it.autoIncrement || (this.primaryKey == listOf(it.id) && it.type.scalar == ScalarType.LONG),
                "Auto increment requires a single integer primary key",
            )
        }
        // Single-column flags remain normalized views for existing column renderers and consumers.
        this.columns = columns.map { column -> column.copy(
            primaryKey = this.primaryKey == listOf(column.id),
            unique = this.uniqueKeys.any { it == listOf(column.id) },
        ) }
    }

    fun isUnique(columns: List<ColumnId>): Boolean = columns.isNotEmpty() && columns.distinct().size == columns.size &&
        (primaryKey.toSet() == columns.toSet() || uniqueKeys.any { it.toSet() == columns.toSet() })

    fun column(id: ColumnId): ColumnDef = columns.find { it.id == id }
        ?: throw InvalidStatement("Unknown column ${id.table.name}.${id.name}")
}

class DbSchema(tables: List<TableDef>) {
    val tables: List<TableDef> = tables.toList()

    init {
        if (tables.map { it.id }.distinct().size != tables.size) throw InvalidSchema("Duplicate table")
    }

    fun table(id: TableId): TableDef = tables.find { it.id == id }
        ?: throw InvalidStatement("Unknown table ${id.name}")
}
