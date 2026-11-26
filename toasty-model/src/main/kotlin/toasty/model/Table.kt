package toasty.model

import toasty.core.ColumnDef
import toasty.core.ColumnId
import toasty.core.InvalidSchema
import toasty.core.TableDef
import toasty.core.TableId

/** The single storage definition builder used by Table. */
internal class TableBuilder internal constructor(name: String) {
    private val table = TableId(name)
    private val columns = linkedMapOf<String, ColumnDef>()
    private var frozen: TableDef? = null
    private var frozenPrimaryKey: List<ColumnId>? = null
    private val uniqueKeys = mutableListOf<List<ColumnId>>()

    @Synchronized
    fun <T> column(
        name: String,
        codec: ValueCodec<T>,
        key: Boolean = false,
        auto: Boolean = false,
        unique: Boolean = false,
    ): ColumnDef {
        checkMutable()
        if (name in columns) throw InvalidSchema("Duplicate table column $name")
        return ColumnDef(
            ColumnId(table, name), codec.type, primaryKey = key, autoIncrement = auto, unique = unique,
        ).also { columns[name] = it }
    }

    @Synchronized
    internal fun build(primaryKey: List<ColumnId>?): TableDef {
        frozen?.let {
            if (primaryKey != frozenPrimaryKey) throw InvalidSchema("Table primary key has already been frozen")
            return it
        }
        return TableDef(table, columns.values.toList(), primaryKey.orEmpty(), uniqueKeys).also {
            frozenPrimaryKey = primaryKey?.toList()
            frozen = it
        }
    }

    @Synchronized
    internal fun unique(columns: List<ColumnId>) {
        checkMutable()
        if (uniqueKeys.any { it.toSet() == columns.toSet() }) throw InvalidSchema("Duplicate unique constraint")
        uniqueKeys += columns.toList()
    }

    @Synchronized
    internal fun unique(column: ColumnId) {
        checkMutable()
        val current = columns[column.name]?.takeIf { it.id == column } ?: throw InvalidSchema("Unknown table column")
        columns[column.name] = current.copy(unique = true)
    }

    @Synchronized
    internal fun checkMutable() {
        if (frozen != null) throw InvalidSchema("Table definition has already been frozen")
    }

    @Synchronized
    internal fun nullable(column: ColumnId) {
        checkMutable()
        val current = columns[column.name]?.takeIf { it.id == column } ?: throw InvalidSchema("Unknown table column")
        if (current.primaryKey || current.autoIncrement) throw InvalidSchema("Primary keys and auto-increment columns cannot be nullable")
        columns[column.name] = current.copy(type = current.type.copy(nullable = true))
    }
}

/** Physical columns and the default construction of an ordinary Kotlin domain value. */
abstract class Table<S : Any>(name: String) : Columns<S>(), SchemaSource {
    private val schemaId = "table:$name"
    private val builder = TableBuilder(name)
    private val complete by lazy { super.mapper(::decode) }

    protected abstract fun decode(row: Row<S>): S
    internal fun defaultMapping(): Projection<S, S> = complete

    val definition: TableDef get() = synchronized(this) { builder.build(primaryKeyColumns()) }

    /** A table's primary key; declare after applying the column's nullable/transform modifiers. */
    open val primaryKey: PrimaryKey? = null

    inner class PrimaryKey(vararg columns: Path<S, *>) {
        internal val owner = this@Table
        internal val columns: List<ColumnId> = constraintColumns(columns.toList())
    }

    private fun primaryKeyColumns(): List<ColumnId>? = primaryKey?.let {
        if (it.owner !== this) throw InvalidSchema("Primary key belongs to another table definition")
        it.columns
    }

    @Synchronized
    protected fun unique(vararg columns: Path<S, *>) {
        val fields = columns.toList()
        val ids = constraintColumns(fields, freeze = false)
        builder.unique(ids)
        fields.forEach { it.freeze() }
    }

    @Synchronized
    private fun constraintColumns(columns: List<Path<S, *>>, freeze: Boolean = true): List<ColumnId> {
        if (columns.isEmpty()) throw InvalidSchema("A key requires columns")
        columns.forEach(::requireDeclared)
        val ids = columns.map { it.column }
        if (ids.distinct().size != ids.size) throw InvalidSchema("Duplicate key column")
        if (freeze) columns.forEach { it.freeze() }
        return ids
    }

    override fun schemaId(): String = schemaId
    override fun storageSchema(): TableDef = definition

    protected final override fun <T> column(name: String, codec: ValueCodec<T>): Path<S, T> =
        column(name, codec, key = false)

    @Synchronized
    protected fun <T> column(
        name: String,
        codec: ValueCodec<T>,
        key: Boolean = false,
        auto: Boolean = false,
        unique: Boolean = false,
    ): Path<S, T> {
        val column = builder.column(name, codec, key = key, auto = auto, unique = unique)
        return register(Path<S, T>(root, column.id, codec))
    }

    protected final override fun long(name: String): Path<S, Long> = column(name, LongCodec)
    protected final override fun string(name: String): Path<S, String> = column(name, StringCodec)
    protected final override fun boolean(name: String): Path<S, Boolean> = column(name, BooleanCodec)
    protected final override fun int(name: String): Path<S, Int> = column(name, IntCodec)
    protected final override fun double(name: String): Path<S, Double> = column(name, DoubleCodec)
    protected final override fun bytes(name: String): Path<S, ByteArray> = column(name, BytesCodec)

    protected fun long(name: String, key: Boolean = false, auto: Boolean = false, unique: Boolean = false): Path<S, Long> =
        column(name, Codecs.long, key = key, auto = auto, unique = unique)

    protected fun string(name: String, key: Boolean = false, unique: Boolean = false): Path<S, String> =
        column(name, Codecs.string, key = key, unique = unique)

    protected fun boolean(name: String, key: Boolean = false, unique: Boolean = false): Path<S, Boolean> =
        column(name, Codecs.boolean, key = key, unique = unique)

    protected fun int(name: String, key: Boolean = false, auto: Boolean = false, unique: Boolean = false): Path<S, Int> =
        column(name, IntCodec, key = key, auto = auto, unique = unique)

    protected fun double(name: String, key: Boolean = false, unique: Boolean = false): Path<S, Double> =
        column(name, DoubleCodec, key = key, unique = unique)

    protected fun bytes(name: String, key: Boolean = false, unique: Boolean = false): Path<S, ByteArray> =
        column(name, BytesCodec, key = key, unique = unique)

    /** Declares this physical column independently unique without changing its value conversion. */
    protected fun <T> Path<S, T>.unique(): Path<S, T> = synchronized(this@Table) {
        requireDeclared(this)
        builder.unique(column)
        this
    }

    protected fun <T, D> Path<S, T>.transform(encode: (D) -> T, decode: (T) -> D): Path<S, D> =
        transformField(this, encode, decode)

    protected final override fun <T, D> transformField(field: Field<S, T>, encode: (D) -> T, decode: (T) -> D): Path<S, D> {
        val column = (field as? Path<*, *>)?.column ?: throw InvalidSchema("Table fields require a physical column")
        return replace(field, Path<S, D>(root, column, field.codec.transform(encode, decode)), builder::checkMutable)
    }

    protected fun <T : Any> Path<S, T>.nullable(): Path<S, T?> = nullableField(this)

    protected final override fun <T : Any> nullableField(field: Field<S, T>): Path<S, T?> {
        val column = (field as? Path<*, *>)?.column ?: throw InvalidSchema("Table fields require a physical column")
        return replace(field, Path<S, T?>(root, column, field.codec.nullable())) { builder.nullable(column) }
    }

    internal fun querySource(): QuerySource = QuerySource(root, definition)

    @Synchronized
    internal final override fun rowMapping(): RowProjection<S, Row<S>> {
        builder.build(primaryKeyColumns())
        return super.rowMapping()
    }
}

// Receiver inference preserves the concrete table scope, without an unchecked self-type cast.
fun <S : Table<M>, M : Any> S.select(): SelectQuery<M, S, M> = from(this).select()

fun <S : Table<M>, M : Any> S.where(predicate: S.() -> Predicate<M>): FilteredFrom<M, S> = from(this).where(predicate)

fun <S : Table<M>, M : Any, R> S.select(block: S.() -> Projection<M, R>): SelectQuery<M, S, R> = from(this).select(block)

fun <S : Table<M>, M : Any, R> S.select(column: Expression<M, R>): SelectQuery<M, S, R> = from(this).select(column)

fun <S : Table<M>, M : Any> S.select(vararg columns: Expression<M, *>): SelectQuery<M, S, Row<M>> = from(this).select(*columns)

/** Selects the given expressions and maps each returned row to a Kotlin value. */
fun <S : Table<M>, M : Any, R> S.select(
    column: Expression<M, *>,
    vararg remaining: Expression<M, *>,
    transform: (Row<M>) -> R,
): SelectQuery<M, S, R> = from(this).select(column, *remaining, transform = transform)

fun <S : Table<M>, M : Any, R> S.select(mapper: Projection<M, R>): SelectQuery<M, S, R> = from(this).select(mapper)

fun <S : Table<M>, M : Any> S.insert(block: S.(Changes<M>) -> Unit): TableInsert<M> {
    val source = querySource()
    val changes = Changes<M>(source.root)
    block(changes)
    return TableInsert(source, changes.values, defaultMapping())
}

fun <S : Table<M>, M : Any> insertInto(table: S, block: S.(Changes<M>) -> Unit): TableInsert<M> = table.insert(block)
