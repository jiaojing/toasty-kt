# Toasty Kotlin 整体设计

状态：2026-10-29。已按 DAO / 手写 Table / 统一 Query 收敛公共 API。
完整路线与停止线见 [里程碑路线图](roadmap.md)，当前推进 [可接入候选版](features/2026-10-adoption-milestone/feature.md)。

## 定位

独立 Kotlin/JVM SQL 数据访问库。普通 DAO 持有 Database，领域对象保持普通 Kotlin 类型。
单表条件、投影和写入使用类型化 DSL；复杂 JOIN、CTE 和窗口查询使用参数化 SQL；常用单表聚合复用相同 DSL。
结果构造显式声明，没有模型基类、运行时代理、构造器反射或属性访问触发数据库 I/O。

Rust Toasty 提供 Operation / Connector 的执行分层参考；Ktorm 的 BaseTable 提供列与默认映射的组织参考。
Exposed 只作为 Kotlin 代码实现参考。这些项目都不是运行时依赖。

| 定义 | 责任 |
| --- | --- |
| Table<T> | 物理列、约束、codec，以及默认 Row<T> → T 构造 |
| Mapping<T> | 由 `mapping { … }` 或投影构造的结果映射，包含输出标签、codec 和 T 构造 |
| Projection<S, T> | 保留字段作用域 S 的查询投影，负责 SQL 选择项并提供 Mapping<T> |
| Query<T> | 行类型为 T 的只读查询，默认运行结果为 List<T>，不含执行环境 |
| Command<R> | 运行结果为 R 的执行描述，读取和写入共用；Query<T> 是 Command<List<T>> |
| Database | 唯一的运行入口，协调执行、结果处理和事务作用域 |

## Model、Table 与映射

```kotlin
data class Team(val code: String, val name: String)

object Teams : Table<Team>("team") {
    @FindBy @DeleteBy val code = string("code")
    val name = string("name")
    override val primaryKey = PrimaryKey(code)
    override fun decode(row: Row<Team>) = Team(row[code], row[name])
}
```

存储声明与默认 mapping 放在 Table 定义内，不通过构造器传解码函数。
T 不要求 data class、注解、框架接口或持久化身份；框架只依赖显式的 Row → T 构造。
默认 mapper 在字段初始化完成后延迟构建并缓存；存储定义与列注册在使用前冻结。
基础列统一使用 long/string/boolean/int/double/bytes，定义阶段的 .nullable() 返回可空字段并同步 schema。
已被 schema/投影使用的声明不可修改，替换前的旧字段句柄失效。

Columns<S> 是共享类型化布局，Field<S,T> 描述逻辑输出，Expression<S,T> 提供 SQL 表达式，物理 Path<S,T> 再提供 ColumnId。
Table<T> 和 `mapping { … }` 复用同一套 Row、列布局与 codec。结构化投影和原生 SQL 都用 Mapping<T> 解码结果。
结果标签对应 SQL 输出别名，不要求有同名物理列；Table 默认映射按物理列名匹配。
不同布局实例不能混用；未选列、缺列、重复标签、非法 NULL、类型和结果宽度不匹配明确失败。

## 构造与执行

```kotlin
val query: Query<Team> = from(Teams).select()
    .where { code eq "dev" }
    .orderBy { name.asc() }
    .limit(20)

val teams = database.run(query)
val names = teams.map { it.name.uppercase() }
```

from(table) 是独立 DSL 源，不持有 Database。Teams.select/where/insert 是普通 Kotlin 简写，复用相同实现。
表源默认读取 Table 模型。表上的 where 返回 FilteredFrom，提供 update/delete。
select 确定返回列和解码。单列表达式直接返回该表达式的 Kotlin 类型，多个列表达式可用 Row 读取或在 select 中构造结果。
select 后仍可 where/orderBy/limit/offset/distinct/groupBy/having。带排序、limit/offset、distinct、分组或 HAVING 的源不能用于 bulk mutation，以免静默改变写入范围。

公共构造遵循“目标范围 → 操作 → 结果 → 执行”。读取源默认选择 Table 模型；
where 确定范围，update 固定赋值，delete 固定删除目标；操作生成后不再修改条件或添加读取子句。
写入描述 TableMutation<T> 继承 Command<Long>，默认返回影响行数；returning 声明返回列和映射后得到 Query<R>。
TableInsert<T> 保留为插入入口，复用相同返回实现；UPDATE/DELETE 不各建一套结果 API。

DSL 是 SQL 子句的构造器。where 总是源行过滤，having 总是聚合结果过滤；
select 不把后续条件的作用域切换为 DTO，limit 不在调用位置提前截取数据。
读取的独立子句可部分换序；多次 where/having 用 AND，orderBy 追加，limit/offset 后值覆盖，distinct 幂等开启。
需要先分页再过滤、多次聚合或投影后继续查询时，使用显式 SQL 子查询，不自动改写成关系运算管道。

Query<R> 是共用执行契约，只含结果类型泛型；From/SelectQuery 在构造阶段保留字段作用域。
SQL、结构化 SELECT、RETURNING 和显式 include 共用 Query。不同构造入口保留各自能力：
不会给任意 SQL 文本提供 where/orderBy 拼接，也不会让结果投影暴露写入。
显式 hasMany/include 先查询父行，再按父键批量读取子行，返回 Related。跨表筛选、聚合和 DTO 投影可以直接写 SQL。

查询是不可变描述，不绑定连接或事务，不缓存已经执行的结果，没有 iterator/Sequence/map 入口。
同一个描述可以在兼容 Database 上重复执行，每次读取当时的数据。
领域映射由 Table.decode、`mapping { … }` 或 `select` 的投影提供；取得结果后，业务转换使用普通 Kotlin 集合。

| 构造值 | 运行结果 | 执行方式 |
| --- | --- | --- |
| Query<T> | List<T> | query.runOn(database) |
| query.one() | 恰好一行 T | command.runOn(database) |
| query.oneOrNull() | 零或一行 T?，多行失败 | command.runOn(database) |
| 普通写入 Command<Long> | 受影响行数 Long | command.runOn(database) |

one/oneOrNull 只是构造基数约定，没有 I/O。runOn 只转发 Database.run；所有读取和写入只有这一组执行语义。
SQL limit 与结果基数独立，one 不等于 limit(1)，不能通过截断掩盖多行。
基数在调用领域构造前检查；一行 NULL 与无行分开。结构化 SELECT 最多可探测两行；
需要第一行时在查询中显式 limit(1)。SQL 保持原样；RETURNING 不追加 LIMIT、不重复写入。
首期结果完整缓冲，statement/result set 在执行返回前关闭，大结果集由调用方分页。

Database.preview 共用后端实际 SQL 序列化，在连接前返回 SQL/参数组/结果列；不承担数据库语义检查。
单表条件支持比较、AND/OR/NOT、NULL、IN 和 LIKE，采用 SQL NULL 与数据库存储比较语义；见 [条件](table-api.md#单表条件)。
可选 Connector.observed 在原连接上记录语句级耗时和失败，不另建执行器或持有结果行。
batch(items) 构造同 SQL 普通写入命令，驱动使用 JDBC 批处理；独立批次原子提交，已有事务失败后 rollback-only。
能力、未知成功计数和限制见 [预览与批处理](sql-execution.md)。

## DAO 与事务

```kotlin
class TeamDao(private val database: Database) {
    suspend fun get(code: String): Team? =
        Teams.where { Teams.code eq code }.oneOrNull().runOn(database)
}

database.transaction { tx ->
    val teams = TeamDao(tx)
    // 其他 DAO 接收相同 tx
}
```

Database 是 model 前端的执行边界，复用 runtime Db 和 Transaction；连接 owner 仍只有一套。
事务回调接收作用域 Database，DAO 构造器无需理解 Executor 或不同的事务类型。
显式传入该句柄，成功提交，异常或取消回滚；父句柄逃逸、嵌套、并发及过期使用明确拒绝。
不引入全局默认数据库、ThreadLocal 路由或隐式“当前事务”。context parameters 留待后续语法层评估。

自动提交的写入完成后，领域构造失败不能撤销数据；需要一起回滚时使用显式事务。
清理在 NonCancellable 中完成，原始失败保留，清理失败附为 suppressed。
JDBC 阻塞调用隔离到 IO dispatcher，取消不保证已发出的写入未发生；不自动重试写入或 commit。
Connector 的可选 queryTimeout 使用 JDBC 驱动的语句计时，不是 DAO/事务 deadline，也不替代协程取消；
PG 可取消执行，SQLite 主要限制锁等待，详见 [JDBC](jdbc.md#jdbc-语句超时)。
commit 连接失败可能意味着提交结果未知，不能谎称回滚成功。

## KSP 的范围

@FindBy / @DeleteBy 标在 Table 的 Kotlin 列属性上，分别生成普通 findByX / deleteByX 扩展；可单独或同时标注。
参数类型直接取 Path 的值类型，继续使用列已有 codec，支持领域值和 nullable；
不从初始化表达式中的 key/unique 猜测基数，find 始终返回 Query<T>，delete 返回 TableMutation<T>（Command<Long>）。
无 KSP 时可直接手写同样的扩展，不生成专属 Query、Fields、ModelMeta 或更新 builder。

SQL 与结构化操作都直接写在普通 DAO 方法内，使用 sql().bind().rows(mapping) 和同一 Database。
结果标签与构造定义在 Mapping 中。KSP 不生成 DAO 接口实现或 DTO 映射，不转换 SQL 命名参数。
Table 的 decode 手写；KSP 不能给已有 object 注入 override，也不据此引入生成基类或隐式注册。

KSP2 + KotlinPoet 只在编译期使用，符号解析后生成 Spec 声明。
每 Table 独立 isolating 输出，关联实际引用的源文件；跨轮只存名称，未解析类型延期。
名字、imports、关键字和字面量由 KotlinPoet / NameAllocator 处理。
列标记切换、类型依赖和源文件删除验证真实增量行为。细节见 [KSP](ksp.md)。

## SQL、关系与内核

复杂 SQL 通过 sql(text).bind(value).rows(mapping) 构造 Query<R>。
SQL-only 可用 Database(connector)，无需注册查询涉及的 Table。
SQLite 保留原生参数槽；绑定完整性、输出标签、NULL 和存储类型由驱动严格验证。
只执行单条查询/DML；拒绝脚本、DDL/PRAGMA 和事务控制。SQL 词法检查不充当 SQL 语义编译器。

显式 hasMany/include 先分页父记录，再按键分批读取子记录，在同一事务、同一连接中归组。
隐藏关联键不泄漏到用户投影，空父记录不查询子表，绑定预算计入子投影、过滤和排序等实际参数。
关联返回 Related<P,C>，普通内存转换在 fetch 后进行。不自动维护对象图或级联写入。
复杂关联统计和每父分页使用 SQL，详见 [批量关系读取](relations.md)。

```mermaid
flowchart LR
    T[Table / from DSL] --> ST[单表 Statement]
    SQL[SQL / Mapping] --> RAW[RawSql]
    KSP[KSP 列辅助函数] --> T
    ST --> Q[Query / Command]
    RAW --> Q
    Q --> DB[Database 执行边界]
    DB --> RT[runtime / Planner / 生命周期]
    RT --> OP[Operation]
    OP --> CN[Connector / Connection]
```

core 保存存储 schema、类型化值、AST、Operation 和结果，只依赖标准库。
runtime 持有连接与事务、I/O 前验证和有限批量计划；model 持有应用前端与纯映射；
jdbc 持有 DataSource 借还、JDBC 执行/清理和 SQL 序列化；sqlite/postgres 持有方言、类型绑定/解码和错误分类。
Operation 不携带应用模型、codec 或 mapper。core 的原生值采用 JDK 不可变值类型，不依赖 JDBC/驱动/池。
主键和唯一约束统一为 TableDef 的列集合元数据；Table 提供 PrimaryKey/unique 声明，单列参数归一到同一结构。
schema 注册匹配、组合建表和多列冲突目标验证共用该定义；不将组合键组成列视作独立唯一，见 [表级约束](table-api.md#表级约束)。
指定键的插入冲突保存在 Statement.Insert.conflict：忽略或显式更新，后者可区分旧列与 Expr.Incoming。
沿用 Operation.QuerySql；Planner 验证契约和能力，JDBC 按方言生成一条原子 ON CONFLICT 语句，
结果仍通过既有计数或 Query 映射。不能满足指定目标语义的 Connector 明确拒绝，见 [插入冲突](table-api.md#插入冲突)。
不预建 HIR/MIR、通用执行虚拟机或 KV 后端规划。JDBC 共性按两个真实后端提取，见 [JDBC](jdbc.md)。

## 后续范围与兼容

实验性 API 已移除 @Model 前端、旧 fetch* / …On 入口和 @Lookup 标记。
本次继续移除 @Query 接口生成和仅供 DTO 生成使用的 @Column；consumer 改为普通 DAO 与显式 Mapping。
仅保留 quickstart 示例，不再区分 manual-table；存储 schema 和数据协议不变。
具体替换表见 [迁移说明](model-api.md)。

常用 codec 已扩展，表示与精度见 [值类型](codecs.md)。新增 DOUBLE/BYTES 与批写入 Operation 要求外部穷尽分支重编译。
DataSource 与 PostgreSQL 已接入，原生 UUID/numeric/时间通过显式 Native*Codec 选择，旧 TEXT codec 保持。
常用单表条件与显式 JDBC queryTimeout 已接入。迁移工具使用现有 DataSource 接线，由应用管理 schema 版本。
普通 DAO、投影与 SQL 组合见 [quickstart](../examples/quickstart/README.md)；两后端的行为由共享驱动契约验证。
JSON 已有独立存储类型与应用 codec 接线，PG 默认 JSONB，SQLite 显式 TEXT 校验；见 [JSON](json.md)。
本地 Maven 与纯手写/KSP 两个独立消费工程验证已接入，见 [消费](consuming.md)。
后续按消费方需求评估 SQL 列表参数、MySQL 及正式制品仓库接线。
复杂查询 DSL、自动对象管理、KV 和流式读取均需独立场景。
当前 Kotlin 2.4.21、KSP 2.3.12、KotlinPoet 2.4.0、Gradle 8.14.4，产物 JVM 17，本地验证 JDK 23。

## 单表统计与表达式

SELECT 由 SelectItem(expression, alias) 描述，类型从 schema 与 AST 推导，避免调用方伪造结果类型。
COUNT/MIN/MAX、GROUP BY/HAVING、计算投影和表达式更新共享 Expression、Projection、Query 和 Command。
别名留在输出项，条件和排序渲染表达式本身，参数按实际 SQL 出现顺序绑定并计入预算。
源列与领域 codec 的分离、空值、数值规则及范围见 [Table API](table-api.md#聚合与计算投影)。

底层 Statement.Select.copy 使用 projection；Assignment/Order 使用 expression。
物理 ColumnId 列表的 Select 构造、Value 字面量 Assignment 构造和物理 Order 构造便利入口保留。
这是存储 AST 的源码变更；应用 Table/DAO 的既有查询无需迁移。

## 去重与分页

From 直接持有一份 Statement.Select，通过 copy 改变相应子句，避免每个入口平行传递全部查询状态。
distinct/offset 复用现有 Query 和映射；SQL 去重先于分页与领域解码，one/oneOrNull 对声明的结果页检查基数。
DISTINCT 排序须选择对应表达式，使用输出序号避免重复参数表达式的等价性问题。
SQLite 独立 OFFSET 的 LIMIT -1 仅在方言序列化处理，不进入公共查询语义或绑定预算。

include 的父分页保留 OFFSET；DISTINCT 投影需要显式选择相应关联 key，禁止隐藏 key 改变原去重含义。
子语句不接受全局分页。规则与示例见 [去重与分页](table-api.md#去重与分页)。
