package toasty.core

sealed interface Expr {
    data class Column(val id: ColumnId) : Expr
    /** Proposed INSERT value, available only in its conflict update assignments. */
    data class Incoming(val id: ColumnId) : Expr
    data class Literal(val value: Value) : Expr
    data class Eq(val left: Expr, val right: Expr) : Expr
    data class Compare(val left: Expr, val operator: Comparison, val right: Expr) : Expr
    data class And(val predicates: List<Expr>) : Expr
    data class Or(val predicates: List<Expr>) : Expr
    data class Not(val operand: Expr) : Expr
    data class IsNull(val operand: Expr) : Expr
    data class In(val operand: Expr, val values: List<Value>) : Expr
    data class Aggregate(val function: AggregateFunction, val operand: Expr? = null) : Expr
    data class Arithmetic(val left: Expr, val operator: ArithmeticOperator, val right: Expr) : Expr
    data class Like(val operand: Expr, val pattern: String, val escape: Char = '\\') : Expr
}

enum class Comparison { NE, GT, GTE, LT, LTE }

enum class AggregateFunction { COUNT, MIN, MAX }
enum class ArithmeticOperator { ADD, SUBTRACT, MULTIPLY }

data class SelectItem(val expression: Expr, val alias: String? = null) {
    init { require(alias == null || (alias.isNotBlank() && '\u0000' !in alias)) { "Invalid projection alias" } }
}

data class Assignment(val column: ColumnId, val expression: Expr) {
    constructor(column: ColumnId, value: Value) : this(column, Expr.Literal(value))
}

/** A complete primary/unique key and its conflict action. Column order does not change key identity. */
data class InsertConflict(val target: List<ColumnId>, val action: ConflictAction) {
    constructor(target: ColumnId, action: ConflictAction) : this(listOf(target), action)
}

sealed interface ConflictAction {
    data object DoNothing : ConflictAction
    data class Update(val values: List<Assignment>) : ConflictAction
}
enum class Direction { ASC, DESC }
data class Order(val expression: Expr, val direction: Direction = Direction.ASC) {
    constructor(column: ColumnId, direction: Direction = Direction.ASC) : this(Expr.Column(column), direction)
}

/** Storage-level statements produced by the Table DSL. */
sealed interface Statement {
    val table: TableId

    data class Select(
        override val table: TableId,
        val projection: List<SelectItem>,
        val where: Expr? = null,
        val orderBy: List<Order> = emptyList(),
        val limit: Int? = null,
        val groupBy: List<Expr> = emptyList(),
        val having: Expr? = null,
        val offset: Int? = null,
        val distinct: Boolean = false,
    ) : Statement {
        constructor(
            table: TableId, columns: Collection<ColumnId>, where: Expr? = null,
            orderBy: List<Order> = emptyList(), limit: Int? = null, offset: Int? = null, distinct: Boolean = false,
        ) : this(table, columns.map { SelectItem(Expr.Column(it)) }, where, orderBy, limit, offset = offset, distinct = distinct)
    }

    data class Insert(
        override val table: TableId,
        val values: List<Assignment>,
        val returning: List<ColumnId> = emptyList(),
        val conflict: InsertConflict? = null,
    ) : Statement

    data class Update(
        override val table: TableId,
        val values: List<Assignment>,
        val where: Expr? = null,
        val returning: List<ColumnId> = emptyList(),
    ) : Statement

    data class Delete(
        override val table: TableId,
        val where: Expr? = null,
        val returning: List<ColumnId> = emptyList(),
    ) : Statement
}

/** Physical RETURNING remains independent of SELECT expression projections. */
fun Statement.returningColumns(): List<ColumnId> = when (this) {
    is Statement.Select -> emptyList()
    is Statement.Insert -> returning
    is Statement.Update -> returning
    is Statement.Delete -> returning
}

fun DbSchema.resultColumns(statement: Statement): List<ResultColumn> {
    val table = table(statement.table)
    return if (statement is Statement.Select) statement.projection.map {
        ResultColumn(it.alias ?: (it.expression as? Expr.Column)?.id?.name,
            table.expressionType(it.expression) ?: throw InvalidStatement("SELECT requires a typed expression"))
    } else statement.returningColumns().map { ResultColumn(it.name, table.column(it).type) }
}
