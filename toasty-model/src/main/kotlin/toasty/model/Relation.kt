package toasty.model

import toasty.core.Expr
import toasty.core.SelectItem
import toasty.core.isGrouped
import toasty.core.resultColumns
import toasty.core.ColumnId
import toasty.core.InvalidSchema
import toasty.core.InvalidResult
import toasty.core.InvalidStatement
import toasty.core.SqlPreview
import toasty.core.Statement
import toasty.core.UnsupportedFeature
import toasty.runtime.BatchReadPlan
import toasty.runtime.Executor

data class Related<P, C>(val parent: P, val children: List<C>)

class HasMany<S : Any, C> internal constructor(
    internal val key: Path<S, *>,
    internal val children: SelectQuery<*, *, C>,
    internal val foreignKey: ColumnId,
)

fun <S : Any, T : Any, F : Table<T>, C, K : Any> hasMany(
    key: Path<S, K>, children: SelectQuery<T, F, C>, foreignKey: Path<T, K>,
): HasMany<S, C> = relation(key, children, foreignKey)

@JvmName("hasManyNullableForeignKey")
fun <S : Any, T : Any, F : Table<T>, C, K : Any> hasMany(
    key: Path<S, K>,
    children: SelectQuery<T, F, C>,
    foreignKey: Path<T, K?>,
): HasMany<S, C> = relation(key, children, foreignKey)

private fun <S : Any, T : Any, F : Table<T>, C> relation(
    key: Path<S, *>,
    children: SelectQuery<T, F, C>,
    foreignKey: Path<T, *>,
): HasMany<S, C> {
    foreignKey.requireRoot(children.source.root)
    if (key.codec.type.nullable || key.codec.type.scalar != foreignKey.codec.type.scalar) {
        throw InvalidSchema("Relation key types do not match")
    }
    if (children.selectStatement.isGrouped()) throw InvalidStatement("Relations cannot use grouped child queries")
    if (children.selectStatement.limit != null) throw InvalidStatement("Relation child query cannot have a global LIMIT")
    if (children.selectStatement.offset != null) throw InvalidStatement("Relation child query cannot have a global OFFSET")
    requireDistinctKey(children.selectStatement, foreignKey.column)
    return HasMany(key, children, foreignKey.column)
}

private fun requireDistinctKey(statement: Statement.Select, key: ColumnId) {
    if (statement.distinct && statement.projection.none { it.expression == Expr.Column(key) }) {
        throw InvalidStatement("DISTINCT relation projections must explicitly select the relation key")
    }
}

internal fun <S : Any, F : Table<S>, P, C> includeQuery(
    parent: SelectQuery<S, F, P>,
    relation: HasMany<S, C>,
): Query<Related<P, C>> {
    relation.key.requireRoot(parent.source.root)
    val key = parent.source.table.column(relation.key.column)
    if (!parent.source.table.isUnique(listOf(key.id)) || key.type.nullable) {
        throw InvalidSchema("Has-many requires a non-null unique parent key")
    }
    if (parent.selectStatement.isGrouped()) throw InvalidStatement("Relations cannot use grouped parent queries")
    requireDistinctKey(parent.selectStatement, relation.key.column)
    fun List<SelectItem>.withKey(id: ColumnId): List<SelectItem> =
        if (any { it.expression == Expr.Column(id) }) this else this + SelectItem(Expr.Column(id))

    val parentColumns = parent.selected.selectItems().withKey(relation.key.column)
    val childColumns = relation.children.selected.selectItems().withKey(relation.foreignKey)
    val plan = BatchReadPlan(
        parent = parent.selectStatement.copy(projection = parentColumns),
        parentKey = relation.key.column,
        children = relation.children.selectStatement.copy(projection = childColumns),
        foreignKey = relation.foreignKey,
    )
    val reader = IncludeQueryReader(
        parentSource = parent.source,
        childSource = relation.children.source,
        plan = plan,
        parentMapping = parent.selected.mapping,
        childMapping = relation.children.selected.mapping,
    )
    return Query(reader)
}

private class IncludeQueryReader<P, C>(
    private val parentSource: QuerySource,
    private val childSource: QuerySource,
    private val plan: BatchReadPlan,
    private val parentMapping: Mapping<P>,
    private val childMapping: Mapping<C>,
) : QueryReader<Related<P, C>> {
    private val parentKeyIndex = plan.parent.projection.indexOfFirst {
        it.expression == Expr.Column(plan.parentKey)
    }

    override fun preview(executor: Executor, maxRows: Int?): SqlPreview =
        throw UnsupportedFeature("static SQL preview for a dependent read")

    override suspend fun readRows(executor: Executor, maxRows: Int?): QueryRows<Related<P, C>> {
        parentSource.validate(executor)
        childSource.validate(executor)
        val parentStatement = plan.parent.withMaxRows(maxRows)
        val result = executor.execute(plan.copy(parent = parentStatement))
        val expectedParent = executor.schema.resultColumns(parentStatement).map { it.type }
        val expectedChild = executor.schema.resultColumns(plan.children).map { it.type }
        if (result.parents.shape.columns != expectedParent || result.childShape.columns != expectedChild) {
            throw InvalidResult("Included result shape does not match its projections")
        }
        return QueryRows(result.parents.rows.size) { index ->
            val row = result.parents.rows[index]
            val parentKey = row[parentKeyIndex]
            val children = result.childrenByKey[parentKey].orEmpty().map {
                childMapping.decode(it.take(childMapping.columns.size))
            }
            Related(parentMapping.decode(row.take(parentMapping.columns.size)), children)
        }
    }
}
