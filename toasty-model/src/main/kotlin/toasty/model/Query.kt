package toasty.model

import toasty.core.Expr
import toasty.core.InvalidStatement
import toasty.core.Statement

/** A table source independent of any database. */
open class From<M : Any, T : Table<M>> internal constructor(
    protected val table: T,
    internal val source: QuerySource = table.querySource(),
    private val selection: Statement.Select = Statement.Select(source.table.id, table.defaultMapping().selectItems()),
) : Query<M>(resultReader(source, selection, table.defaultMapping())) {
    internal fun statement(columns: List<toasty.core.SelectItem>): Statement.Select = selection.copy(projection = columns)

    fun where(block: T.() -> Predicate<M>): FilteredFrom<M, T> {
        val predicate = table.block()
        if (predicate.root !== source.root) throw InvalidStatement("Predicate belongs to another query root")
        val filter = selection.where?.let { Expr.And(listOf(it, predicate.expression)) } ?: predicate.expression
        return FilteredFrom(table, source, selection, filter)
    }

    fun orderBy(block: T.() -> ModelOrder<M>): From<M, T> {
        val order = table.block()
        if (order.root !== source.root) throw InvalidStatement("Order belongs to another query root")
        return From(table, source, selection.copy(orderBy = selection.orderBy + order.order))
    }

    fun limit(count: Int): From<M, T> {
        if (count < 0) throw InvalidStatement("Negative LIMIT")
        return From(table, source, selection.copy(limit = count))
    }

    /** Skips rows from the final result; independent of limit and method call order. */
    fun offset(count: Int): From<M, T> {
        if (count < 0) throw InvalidStatement("Negative OFFSET")
        return From(table, source, selection.copy(offset = count))
    }

    /** Removes duplicate projected storage rows before OFFSET/LIMIT and domain decoding. */
    fun distinct(): From<M, T> = From(table, source, selection.copy(distinct = true))

    fun groupBy(vararg expressions: Path<M, *>): From<M, T> {
        expressions.forEach { it.requireRoot(source.root); it.freeze() }
        return From(table, source, selection.copy(groupBy = selection.groupBy + expressions.map { it.expression }))
    }

    fun having(block: T.() -> Predicate<M>): From<M, T> {
        val predicate = table.block()
        if (predicate.root !== source.root) throw InvalidStatement("Predicate belongs to another query root")
        val combined = selection.having?.let { Expr.And(listOf(it, predicate.expression)) } ?: predicate.expression
        return From(table, source, selection.copy(having = combined))
    }

    fun select(): SelectQuery<M, T, M> = project(table.defaultMapping())
    fun <R> select(block: T.() -> Projection<M, R>): SelectQuery<M, T, R> = project(table.block())
    fun <R> select(mapper: Projection<M, R>): SelectQuery<M, T, R> = project(mapper)
    fun <R> select(column: Expression<M, R>): SelectQuery<M, T, R> = project(column)
    fun select(vararg columns: Expression<M, *>): SelectQuery<M, T, Row<M>> =
        project(rowProjection(columns.toList(), source.root))

    /** Selects the given expressions and maps each returned row to a Kotlin value. */
    fun <R> select(
        column: Expression<M, *>,
        vararg remaining: Expression<M, *>,
        transform: (Row<M>) -> R,
    ): SelectQuery<M, T, R> = project(RowProjection(RowLayout(listOf(column, *remaining), source.root), transform))

    fun <C> include(relation: HasMany<M, C>): Query<Related<M, C>> = select().include(relation)
    private fun <R> project(projection: Projection<M, R>): SelectQuery<M, T, R> = SelectQuery(this, projection)

    protected fun requireMutationSource() {
        if (selection.limit != null || selection.offset != null || selection.distinct ||
            selection.orderBy.isNotEmpty() || selection.groupBy.isNotEmpty() || selection.having != null) {
            throw InvalidStatement("Ordered, paginated, distinct, or grouped sources cannot be used for bulk mutations")
        }
    }
}

/** A table source with an explicit WHERE predicate. */
class FilteredFrom<M : Any, T : Table<M>> internal constructor(
    table: T,
    source: QuerySource,
    selection: Statement.Select,
    private val filter: Expr,
) : From<M, T>(table, source, selection.copy(where = filter)) {
    fun update(block: T.(Changes<M>) -> Unit): TableMutation<M> {
        requireMutationSource()
        val changes = Changes<M>(source.root)
        table.block(changes)
        return TableMutation(source, Statement.Update(source.table.id, changes.values, filter), table.defaultMapping())
    }

    fun delete(): TableMutation<M> {
        requireMutationSource()
        return TableMutation(source, Statement.Delete(source.table.id, filter), table.defaultMapping())
    }
}

fun <M : Any, T : Table<M>> from(table: T): From<M, T> = From(table)

/** Selected queries are read-only, but retain their source for filtering, ordering, and batching. */
class SelectQuery<M : Any, T : Table<M>, R> internal constructor(
    private val from: From<M, T>,
    internal val selected: Projection<M, R>,
) : Query<R>(resultReader(from.source, from.statement(selected.selectItems()), selected)) {
    internal val source get() = from.source
    internal val selectStatement get() = from.statement(selected.selectItems())

    fun where(block: T.() -> Predicate<M>): SelectQuery<M, T, R> = SelectQuery(from.where(block), selected)
    fun orderBy(block: T.() -> ModelOrder<M>): SelectQuery<M, T, R> = SelectQuery(from.orderBy(block), selected)
    fun limit(count: Int): SelectQuery<M, T, R> = SelectQuery(from.limit(count), selected)
    fun offset(count: Int): SelectQuery<M, T, R> = SelectQuery(from.offset(count), selected)
    fun distinct(): SelectQuery<M, T, R> = SelectQuery(from.distinct(), selected)
    fun groupBy(vararg expressions: Path<M, *>): SelectQuery<M, T, R> = SelectQuery(from.groupBy(*expressions), selected)
    fun having(block: T.() -> Predicate<M>): SelectQuery<M, T, R> = SelectQuery(from.having(block), selected)
    fun <C> include(relation: HasMany<M, C>): Query<Related<R, C>> = includeQuery(this, relation)
}
