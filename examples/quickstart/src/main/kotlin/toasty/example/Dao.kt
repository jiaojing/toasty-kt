package toasty.example

import toasty.Database
import toasty.core.BatchResult
import toasty.model.*
import toasty.sql.sql

class UserDao(private val database: Database) {
    private fun insert(name: String, email: String, enabled: Boolean) = Users.insert {
        it[Users.name] = name
        it[Users.email] = email
        it[Users.enabled] = enabled
    }

    suspend fun create(name: String, email: String, enabled: Boolean): User =
        insert(name, email, enabled).returning().one().runOn(database)

    suspend fun getOrAdd(name: String, email: String, enabled: Boolean): User =
        insert(name, email, enabled).onConflict(Users.email).doNothing()
            .returning().oneOrNull().runOn(database)
            ?: Users.findByEmail(email).one().runOn(database)

    suspend fun upsert(name: String, email: String, enabled: Boolean): User =
        insert(name, email, enabled).onConflict(Users.email).doUpdate {
            it[Users.name] = incoming(Users.name)
            it[Users.enabled] = incoming(Users.enabled)
        }.returning().one().runOn(database)

    suspend fun find(id: Long): User? = Users.findById(id).oneOrNull().runOn(database)
    suspend fun page(afterId: Long, namePattern: String, limit: Int = 100): List<User> =
        Users.where { (id gt afterId) and (enabled eq true) and name.like(namePattern) }
            .orderBy { id.asc() }.limit(limit).runOn(database)

    suspend fun rename(id: Long, name: String): Long =
        Users.where { Users.id eq id }.update { it[Users.name] = name }.runOn(database)

    suspend fun renameAndGet(id: Long, name: String): User? =
        Users.where { Users.id eq id }.update { it[Users.name] = name }
            .returning().oneOrNull().runOn(database)

    suspend fun summary(id: Long): UserSummary? =
        sql("SELECT id, display_name AS name FROM users WHERE id = ?")
            .bind(id).rows(UserSummaryMapping).oneOrNull().runOn(database)

    suspend fun stats(enabled: Boolean): List<UserStats> = sql("""
        SELECT u.id AS user_id, u.display_name AS user_name, COUNT(t.id) AS todo_count
        FROM users u LEFT JOIN todos t ON t.user_id = u.id
        WHERE u.enabled = ?
        GROUP BY u.id, u.display_name ORDER BY u.id
    """.trimIndent()).bind(enabled).rows(UserStatsMapping).runOn(database)
}

data class NewTodo(val title: String, val done: Boolean = false, val note: String? = null)

class TodoDao(private val database: Database) {
    private fun insert(userId: Long, title: String, done: Boolean, note: String?) = Todos.insert {
        it[Todos.userId] = userId
        it[Todos.title] = title
        it[Todos.done] = done
        it[Todos.note] = note
    }

    suspend fun create(userId: Long, title: String, done: Boolean, note: String? = null): Todo =
        insert(userId, title, done, note).returning().one().runOn(database)

    suspend fun createAll(userId: Long, todos: List<NewTodo>): BatchResult =
        batch(todos) { insert(userId, it.title, it.done, it.note) }.runOn(database)

    suspend fun forUser(id: Long): List<Todo> = Todos.findByUserId(id).runOn(database)

    suspend fun pendingUserIds(offset: Int, limit: Int): List<Long> =
        Todos.where { done eq false }.select { userId }.distinct().orderBy { userId.asc() }
            .offset(offset).limit(limit).runOn(database)
}
