package toasty.example

import toasty.model.*

data class UserSummary(val id: Long, val name: String)
data class UserStats(val id: Long, val name: String, val todoCount: Long)

val UserSummaryMapping = mapping<UserSummary> {
    val id = long("id")
    val name = string("name")
    columns(id, name).mapTo(::UserSummary)
}

val UserStatsMapping = mapping<UserStats> {
    val id = long("user_id")
    val name = string("user_name")
    val todoCount = long("todo_count")
    columns(id, name, todoCount).mapTo(::UserStats)
}
