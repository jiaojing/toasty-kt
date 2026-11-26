# 结果列布局 Columns

Columns 描述一行中的具名类型化字段，不要求这行来自某张物理表。
Table 继承 Columns，再增加物理表名、存储列、约束与单表读写能力。
两者共用 Row、Projection 与 ValueCodec。Table<T> 在定义内提供默认 decode。
原生 SQL 的具名结果可在 `mapping<R> { … }` 中声明，生成可复用的 [Mapping<R>](mapping.md)。

## 定义输出列

```kotlin
import toasty.model.*

object Stats : Columns<Stats>() {
    val id = long("user_id")
    val name = string("user_name")
    val todoCount = long("todo_count")
    val note = string("note").nullable()
}

data class UserStats(val id: Long, val name: String, val todoCount: Long, val note: String?)

val statsMapper = Stats.mapper { row ->
    UserStats(row[Stats.id], row[Stats.name], row[Stats.todoCount], row[Stats.note])
}
```

结果列名描述 SQL 输出，例如 `users.id AS user_id` 的 user_id、`COUNT(*) AS todo_count` 的 todo_count。
它不要求数据库里有同名物理列。结果字段的类型是 Field<Stats, T>，无需主键、假 TableId 或表名。
Columns 不实现 SchemaSource，不能传给 schemaOf；结果布局不参与 DDL。

long/string/boolean/int/double/bytes 声明非空基础类型，链式 .nullable() 声明对应的可空类型。
例如 long("uid").nullable() 返回 Field<S, Long?>，int("count") 返回 Field<S, Int>。
column(name, codec) 支持已有领域值 codec，也可通过 column(name, codec).nullable() 增加 SQL NULL。
例如用 LongCodec.transform(...) 将存储 Long 映射成 UserId；不会凭空增加新的数据库原生类型。

nullable 在定义阶段替换该字段，字段名和顺序保持，后续应使用返回的新字段。
字段进入映射投影后不能再改变空性；部分投影只冻结涉及的字段，其他字段仍可声明。
完整 mapper 冻结整个布局。旧字段句柄明确失效，不能继续用于读取或 SQL 表达式。

## 共享 Row 与 mapper

`Columns.mapper` 使用全部声明列。用 `columns` 显式选择子集，并按列引用读取或按顺序传给构造器。

```kotlin
data class UserSummary(val id: Long, val name: String)

val summaryMapper = columns(Stats.id, Stats.name) { row ->
    UserSummary(id = row[Stats.id], name = row[Stats.name])
}
val constructorMapper = columns(Stats.id, Stats.name).mapTo(::UserSummary)
```

两种写法都返回 `Projection`。使用 SQL 表达式构造的投影可传给 `select`。
`sql(...).rows(projection)` 按该投影的列标签和 codec 解码。`mapTo` 支持一至三列，按声明顺序传入列值。
带 lambda 的写法支持任意数量的列，至少选择一列。

Row<S> 通过声明的 Field<S, T> 返回 T，不能混用不同布局的字段。
同一 Columns 类的不同实例也具有独立作用域，混用时明确失败。
读取未选择字段报 InvalidResult；非空字段读取 NULL、存储值类型错误和行宽错误明确失败。
布局与 mapper 中的列名唯一，不接受空白名称或 NUL；首次构造全列 mapper 后冻结列注册。
映射的列清单来自调用时显式传入的字段。

Table 的 Path<S, T> 是 SQL Expression<S, T> 的物理存储形式，后者继承 Field 并支持 eq / inList / asc 等操作。
聚合与算术结果同样是 Expression，可以组合成显式投影。具名 SQL 结果使用逻辑 Field。
SELECT 使用表达式输出项，物理路径以 ColumnId 为叶节点；逻辑结果字段没有物理列转换。

```kotlin
val mapper = Users.mapper { row -> UserSummary(row[Users.id], row[Users.name]) }
val users = Users.where { enabled eq true }.select(mapper).runOn(database)
```

这里 Users 是已有物理 Table；Users.mapper 使用全部声明列，需要裁剪投影时可以使用 `columns(Users.id, Users.name).mapTo(::UserSummary)`。
无主键 Table、Table 的默认 mapper、RETURNING 和批量关系读取仍使用同一套行解码。

## 当前边界与兼容

原生 SQL 接收 Mapping、Columns 或 Projection，并按输出标签匹配，详见 [SQL 与 Mapping](mapping.md)。
Columns 的类型参数表示字段作用域，Mapping 的类型参数表示结果类型。

当前 Table 的类型参数是结果类型，例如 Table<Team>；独立 Columns 仍可使用 Self 标记。
本次实验性 API 的替换与重编译要求见 [迁移说明](model-api.md)。
