package toasty.example

import toasty.model.*

data class User(val id: Long, val name: String, val email: String, val enabled: Boolean)
data class Todo(val id: Long, val userId: Long, val title: String, val done: Boolean, val note: String? = null)

object Users : Table<User>("users") {
    @FindBy @DeleteBy
    val id = long("id", auto = true)

    val name = string("display_name")

    @FindBy
    val email = string("email").unique()

    @DeleteBy
    val enabled = boolean("enabled")

    override val primaryKey = PrimaryKey(id)

    override fun decode(row: Row<User>) = User(row[id], row[name], row[email], row[enabled])
}

object Todos : Table<Todo>("todos") {
    @FindBy @DeleteBy val id = long("id", auto = true)
    @FindBy @DeleteBy val userId = long("user_id")
    val title = string("title")
    val done = boolean("done")
    val note = string("note").nullable()
    override val primaryKey = PrimaryKey(id)
    override fun decode(row: Row<Todo>) = Todo(row[id], row[userId], row[title], row[done], row[note])
}
