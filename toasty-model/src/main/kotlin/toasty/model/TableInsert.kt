package toasty.model

import toasty.core.Assignment
import toasty.core.ColumnId
import toasty.core.ConflictAction
import toasty.core.Expr
import toasty.core.InsertConflict
import toasty.core.Statement

class TableInsert<S : Any> internal constructor(
    private val source: QuerySource,
    private val values: List<Assignment>,
    private val complete: Projection<S, S>,
) : TableMutation<S>(source, Statement.Insert(source.table.id, values), complete) {
    /** Selects a complete declared primary/unique key handled by this insert. */
    fun onConflict(vararg columns: Path<S, *>): ConflictTarget<S> {
        columns.forEach { it.requireRoot(source.root) }
        return ConflictTarget(source, values, complete, columns.map { it.column })
    }
}

/** An incomplete insert description: choose its conflict action before execution. */
class ConflictTarget<S : Any> internal constructor(
    private val source: QuerySource,
    private val values: List<Assignment>,
    private val complete: Projection<S, S>,
    private val target: List<ColumnId>,
) {
    fun doNothing(): TableMutation<S> = command(ConflictAction.DoNothing)

    /** Only these assignments run when the selected constraint conflicts. */
    fun doUpdate(block: ConflictUpdate<S>.(Changes<S>) -> Unit): TableMutation<S> {
        val changes = Changes<S>(source.root)
        ConflictUpdate<S>(source.root).block(changes)
        return command(ConflictAction.Update(changes.values))
    }

    private fun command(action: ConflictAction): TableMutation<S> = TableMutation(
        source, Statement.Insert(source.table.id, values, conflict = InsertConflict(target, action)), complete,
    )
}

/** Expression scope for the update branch; ordinary paths refer to the stored row. */
class ConflictUpdate<S : Any> internal constructor(private val root: Any) {
    fun <T> incoming(column: Path<S, T>): Expression<S, T> {
        column.requireRoot(root)
        column.freeze()
        return Computed(root, "incoming_${column.name}", column.codec, Expr.Incoming(column.column))
    }
}
