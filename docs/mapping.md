# 参数化 SQL 与 Mapping

`Mapping<R>` 是构造完成的结果映射，包含输出标签、codec 和从行构造 `R` 的函数。
`mapping<R> { … }` 在普通 Kotlin 代码里声明输出列和结果构造。

## 定义一次映射

```kotlin
import toasty.model.*
import toasty.sql.sql

data class UserStats(val id: Long, val name: String, val todoCount: Long)

val userStatsMapping = mapping<UserStats> {
    val id = long("user_id")
    val name = string("user_name")
    val todoCount = long("todo_count")

    columns(id, name, todoCount).mapTo(::UserStats)
}

val stats = sql("""
    SELECT u.id AS user_id, u.name AS user_name, COUNT(t.id) AS todo_count
    FROM users u LEFT JOIN todos t ON t.user_id = u.id
    WHERE u.enabled = ?
    GROUP BY u.id, u.name
    ORDER BY u.id
""".trimIndent())
    .bind(true)
    .rows(userStatsMapping)
    .runOn(database)
```

返回 List<UserStats>。Mapping 不注册到 schema，不要求物理表或主键；SQL 可使用 JOIN、聚合和 CTE。
long/string/boolean 及 column(name, codec) 与 Table 相同，nullable 和领域值使用已有 ValueCodec 组合。
支持 Int/Long/Double/String/Boolean、ByteArray、UUID、十进制和时间等 codec 及 nullable，
具体表示、精度和范围见 [值类型](codecs.md)。

`mapping` 在构造期间冻结所选的字段，每次调用都拥有独立的列作用域。
需要自定义转换时，使用 `columns(id, name, todoCount) { row -> … }` 按列引用读取。
`rows(mapping)` 返回 `Query<R>`，执行时按映射声明的输出标签解码。
也可以传入现成的 `Projection`、`Table` 或 `Columns` 复用列布局。`rows(codec)` 解码单列标量，允许任意输出标签。

## 参数、结果与基数

SQL 文本由代码定义。外部值用 `?` 和 `bind` 传入，由 prepared statement 绑定。动态表名、列名和排序方向从代码预设的选项中选择。
Sql 是不可变构造值，每次 bind 返回新实例。多个值按占位符顺序逐项绑定。

```kotlin
val changed = sql("UPDATE users SET name = ? WHERE id = ?")
    .bind("Alice")
    .bind(1L)
    .runOn(tx)

// nullable 和领域值显式带 codec
val query = sql("SELECT ... WHERE id = ?").bind(userId, userIdCodec)
val update = sql("UPDATE users SET note = ? WHERE id = ?")
    .bind(null, StringCodec.nullable()).bind(1L)
```

SQLite 保留原生占位符和参数槽规则。通常使用 ? 按顺序绑定；重复具名参数共享槽，?NNN 使用原生槽编号。
当前不提供 bind(name, value)，也不承诺一份原生 SQL 跨驱动可用。
驱动在执行前要求所有参数槽完整绑定，缺参/多参明确失败；参数预算和 rawSql 能力在连接前检查。

结果按输出标签精确匹配：声明列必须存在且唯一，列顺序可以变化，未使用的额外列可以忽略。
缺列和重名在零行结果时也验证；NULL/存储类型不匹配明确失败，不按 DTO 属性名猜测、不宽松转换。
一对多 SQL 返回平行行，调用方显式分组。

与单表查询共用 Query<R>，默认 runOn 返回 List<R>。one() / oneOrNull() 仅构造基数约定，
执行统一为 runOn(database) / Database.run(command)，基数检查先于 DTO 构造。
原生 SQL 不追加 LIMIT；需要限制结果时在 SQL 中写清楚。结果完整缓冲，大结果集需显式分页。
INSERT/UPDATE/DELETE RETURNING 也通过 rows(mapping) 执行，每次终结只执行一次。

## 执行与事务

sql() 位于现有 toasty-model 模块的 toasty.sql package，未新建模块或另一套执行引擎。
SQL、类型化参数、可选结果标签/类型通过 Operation.RawSql 进入驱动，协议没有 mapper 或模型。
共有 JDBC 执行层与后端方言负责语句边界、参数完整性、结果标签与严格解码，Database 复用 runtime Db/Transaction 的既有生命周期。

SQL-only 使用 Database(connector)，无需注册查询涉及的 Table；Table API 则继续使用 Database(schemaOf(...), connector)。
原生 SQL 和单表操作可在同一个显式事务中混用。事务内必须使用 tx，退出后 tx 失效，同一 tx 拒绝并发。
映射在 JDBC 资源关闭、数据缓冲后执行；独立调用此时连接已关闭，显式 tx 仍保有其连接。
需要让映射失败撤销写入时使用显式事务；自动提交完成后的映射错误不能撤销数据。
取消清理、原始失败与 suppressed 错误、未知 commit 结果、不自动重试继续遵守 runtime 契约。

SQLite 首轮只执行单条 SELECT/WITH/INSERT/UPDATE/DELETE/REPLACE，允许尾部分号和注释。
不开放 DDL、PRAGMA、事务控制或多语句脚本；事务继续使用 Db API。
词法校验识别 SQLite 引号和注释，不编写 SQL 语义编译器；数据库负责语法、列引用和 SQL 函数语义。
注释遵循 [SQLite 原生规则](https://www.sqlite.org/lang_comment.html)，包括块注释延续到输入末尾。
这是执行能力边界，不是执行不可信 SQL 的沙箱。

自定义 Executor 的新重载默认拒绝 raw SQL，既有实现可继续编译；自定义 Connector 需明确发布 rawSql 能力。
SQLite 与 PostgreSQL 均已实现；流式读取尚未实现。DataSource、原生类型和后端区别见 [JDBC](jdbc.md)，
SQL 预览、观测与批量写入见 [执行能力](sql-execution.md)。
真实 consumer 见 [UserDao](../examples/quickstart/src/main/kotlin/toasty/example/Dao.kt) 和
[DTO 映射](../examples/quickstart/src/main/kotlin/toasty/example/Mappings.kt)。

## 当前 MyBatis 的参考点

2026-10-28 核对官方资料，GitHub latest 指向 [MyBatis 3.6.0](https://github.com/mybatis/mybatis-3/releases/tag/mybatis-3.6.0)。
核心仍是独立 SQL、Mapper 接口和结果映射；XML resultMap 描述列到属性/构造参数的对应，
注解提供 @Select、@Results、@ResultMap 复用及 @ConstructorArgs 等入口。
见 [Mapper XML](https://mybatis.org/mybatis-3/sqlmap-xml.html#Result_Maps) 和 [Java API](https://mybatis.org/mybatis-3/java-api.html)。

另一个独立库 [MyBatis Dynamic SQL](https://mybatis.org/mybatis-dynamic-sql/docs/kotlinOverview.html) 提供 Kotlin DSL，
通过 lambda/receiver 包装 SQL 构造，改善 Java platform type、nullable 和重载的使用体验。
该库与核心 Mapper / ResultMap 是不同层，不代表 MyBatis 必须用 DSL。

我们采用 SQL 与结果映射分工、可复用完整定义、构造不可变 DTO 的思路。
Mapping 使用显式 Kotlin 构造，SQL 写在普通 DAO 方法内；不引入 MyBatis 依赖、XML 配置、
属性反射、透明关联加载或自动对象图归并。复杂查询继续直接 SQL。
