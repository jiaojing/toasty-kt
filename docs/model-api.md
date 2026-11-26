# 模型 API 迁移

当前 API 以普通 DAO、手写 Table<T> 和统一 Query<R> 为主。
T 是普通 Kotlin 对象，不要求持久化注解或基类。默认 decode 放在 Table 定义内，
完整用法见 [Table 与 DAO](table-api.md)。

本次实验性 API 收敛移除 @Model / @Key / @Auto / @Unique 及生成的 ModelMeta、Fields、
专属 Query、create/update builder。列约束放回 Table，@FindBy / @DeleteBy 可为选中的列生成普通扩展。
不保留只有转发意义的旧接口或 typealias。

| 旧入口 | 当前入口 |
| --- | --- |
| @Model data class User(...) | 普通 User + Table<User> |
| Table<Users> | Table<User>，override decode(Row<User>) |
| Users.all() | from(Users).select() 或 Users.select() |
| Users.create(...).exec(db) | DAO 方法内 insertInto(Users) {...}.returning().one().runOn(database) |
| Users.fields.id / Users.key | Users.id |
| 生成的字段 update builder | from(Users).where {...}.update {...} |
| ResultQuery<R> | Query<R> |
| query.all/single/singleOrNull(db) | query.runOn(db) / query.one().runOn(db) / query.oneOrNull().runOn(db) |
| query.firstOrNull(db) | 结构化查询 limit(1).oneOrNull().runOn(database)；SQL 中显式 LIMIT |
| query.map {...} | 查询结果用 select(columns…) { row -> … } 或 Table.decode 构造。业务转换在执行后调用 Kotlin map |
| select 后不能修改 SQL | select 后可 where/orderBy/limit，仍然只读 |
| include(...).map {...}.all(db) | include(...).runOn(database).map {...} |
| Db / Transaction 作为 DAO 依赖 | toasty.Database，事务回调也传入 Database 类型 |

底层 Operation、Connector、Planner 和运行时资源生命周期保持；存储 schema 不因 API 迁移改变。
consumer 需要重新编译，不需要由这次 API 改动迁移已有数据库内容。

@FindBy / @DeleteBy 放在 Table 列上，KSP 仅生成普通辅助扩展。
接线与边界见 [KSP](ksp.md)，交付记录见 [统一普通 DAO](features/2026-10-single-dao/feature.md)。

## 统一执行入口迁移

2026-10-29，结果基数与执行环境分开：

| 旧入口 | 当前入口 |
| --- | --- |
| query.listOn(db) / db.fetchList(query) | query.runOn(db) / db.run(query) |
| query.oneOn(db) / db.fetchOne(query) | query.one().runOn(db) / db.run(query.one()) |
| query.oneOrNullOn(db) / db.fetchOneOrNull(query) | query.oneOrNull().runOn(db) / db.run(query.oneOrNull()) |
| command.executeOn(db) / db.execute(command) | command.runOn(db) / db.run(command) |
| @Lookup val code | @FindBy @DeleteBy val code，或者只标需要的一种 |

Query<T> 的 T 仍为行类型，默认运行结果为 List<T>。它现在也是 Command<List<T>>；
one/oneOrNull 返回完整结果为 T/T? 的 Command，只声明基数，没有 I/O。
所有操作通过 runOn 执行。limit(1) 仍是显式 SQL 限制，不替代恰好一行的验证。

## SQL 接口迁移到普通 DAO

2026-10-29，移除 @Query → interface → Impl 的生成路径及其专用 @Column 注解。

| 旧入口 | 当前入口 |
| --- | --- |
| UserQueriesImpl(database) | 普通 UserDao(database) |
| @Query(SQL) suspend fun stats(...) | DAO 方法体中 sql(SQL).bind(...).rows(UserStatsMapping).runOn(database) |
| SQL 中 :name 自动关联方法参数 | SQL 使用后端原生占位符，显式按槽顺序 bind |
| @Column("user_id") val id | Mapping 内 val id = long("user_id")，decode 显式构造 DTO |
| examples:manual-table | 统一使用 examples:quickstart 展示普通 DAO |

可运行实现见 [UserDao](../examples/quickstart/src/main/kotlin/toasty/example/Dao.kt) 和
[Mappings](../examples/quickstart/src/main/kotlin/toasty/example/Mappings.kt)。事务句柄、SQL/DSL 执行与映射契约保持。

## SQL 基础能力扩展

2026-10-29，增加 DOUBLE/BYTES 存储 scalar 与 Value.Float64/Bytes，以及批写入的 Operation.BatchWrite/ExecResponse.Batch。
外部穷尽 when 分支需要补齐新 case 并重编译；自定义后端默认不支持 SQL 预览和批写入，需明确实现 preview 和 batchWrites 能力。
自定义 Executor 的预览/批写入重载默认拒绝，不影响普通执行的源代码实现。
已有 LONG/STRING/BOOLEAN 表表示不变，不隐式迁移数据库；新增 TEXT codec 的表示见 [值类型](codecs.md)。
使用方式见 [预览、观测与批处理](sql-execution.md)。

## DataSource 与 PostgreSQL

2026-10-29，JDBC 执行层移到 toasty-driver-jdbc，SQLite 保留 SqliteConnector(path)，并增加
SqliteConnector(dataSource)；PostgresConnector(dataSource) 接收应用创建的数据源。
DAO 继续只持有 Database。数据源配置和关闭由应用负责，Connector 只借还独立的 autoCommit=true 连接。

ScalarType 增加 UUID/DECIMAL/INSTANT/DATE/DATETIME，Value 增加 Uuid/Decimal/Instant/Date/DateTime。
自定义后端和外部穷尽 when 分支需要补齐这些 case 并重编译；不支持的存储类型应明确拒绝。
新增 Native*Codec 显式选择 PostgreSQL 原生类型，原有 TEXT UUID/十进制/时间 codec 表示保持。
切换为原生 codec 需要调用方安排 schema/数据迁移，库不会自动迁移。使用与精度边界见 [JDBC](jdbc.md)。

## 单表条件与语句超时

2026-10-29，Expr 增加 Compare/Or/Not/Like，Comparison 描述 NE/GT/GTE/LT/LTE。
自定义后端和外部穷尽 Expr 分支需支持相应类型验证、序列化和绑定计数，consumer 重新编译；旧 schema 与 codec 不变。
具体 NULL、LIKE 与范围语义见 [单表条件](table-api.md#单表条件)。

JDBC Connector 构造器新增可选 queryTimeout: Duration?，旧 Kotlin 调用可按原写法重编译。
未设置时保留驱动默认，不加入 Query 或 Operation。新增 StatementCancelled 错误包含 JDBC SQLTimeoutException 和 PG 57014；
原来依赖捕获 BackendFailure 处理 PG 取消的 consumer 应调整捕获分支，不应将其视为协程取消。
驱动差异与资源边界见 [JDBC 超时](jdbc.md#jdbc-语句超时)。

## JSON 存储

2026-10-29，ScalarType 增加 JSON，Value 增加 Json(text)，外部穷尽分支和自定义后端需要补齐并重编译。
JsonCodec 明确选择 JSON 存储，已有 StringCodec.transform 的 TEXT 表示保持。
PG 默认建 JSONB 并读写已有 json/jsonb；SQLite 用显式 TEXT + JSON 校验约束。
消费方切换 codec 需要自己安排 schema/数据迁移。JSON 文本不是 core 层已校验的文档，
SQL NULL 与 JSON null 的区分、数据库规范化和类型限制见 [JSON](json.md)。

库产物新增本地 Maven 验证配置，testFixtures 不作为正常库产品发布；接线见 [独立消费](consuming.md)。

## 基础列与 nullable 修饰

新增 int/double/bytes 简写，Table/Mapping/Columns 的可空列采用 long("uid").nullable()、string("trace").nullable()。
这是定义阶段的类型化替换，不是运行时修改数据库。旧 codec.nullable() 写法保持，存储表示和已建表结构不变。
schema/mapper 已冻结或字段已用于投影时修饰会失败；修饰后的旧句柄失效，应使用 nullable() 返回的新字段。
外部消费者需要重新编译以使用新入口，已存在的查询/执行接口保持。详见 [列定义](table-api.md)。

## 单表聚合与表达式

Path 继承带 SQL 能力的 Expression；select、RowMapper、Row、Query/Command 与 runOn 的使用方式保持。
新增 COUNT/MIN/MAX、物理列 GROUP BY/HAVING、列间比较、加减乘投影及表达式更新，
同一 RowMapper 可以用于 DSL 与原生 SQL 的 rows(mapper)。规则见 [Table API](table-api.md#聚合与计算投影)。

底层 AST 需重新编译，并适配以下源码变化；已建表和存储 codec 不变：

| 原入口 | 新入口 |
| --- | --- |
| Statement.Select.columns / copy(columns = ...) | projection: List<SelectItem> / copy(projection = ...) |
| Assignment.value | expression: Expr；Assignment(column, value: Value) 构造仍支持 |
| Order.column | expression: Expr；Order(column, direction) 构造仍支持 |
| Statement.resultColumns(): List<ColumnId> | DbSchema.resultColumns(statement): List<ResultColumn>；物理 RETURNING 使用 returningColumns() |

SELECT 的 ColumnId 列表构造仍支持，编译器会转换为物理列 SelectItem。
自定义后端的 Expr 穷尽分支需增加 Aggregate/Arithmetic，结果类型和参数计数也需处理投影、HAVING 与排序中的表达式。
GROUP BY 首期只接收物理列，计算分组键仍写原生 SQL；SUM/AVG/除法暂未提供。

## 目标范围与写入结果

update/delete 已从 From 移到 where 返回的 FilteredFrom。原先直接从 from(table) 写入的调用需要补充条件，
整表写入可以改用原生 SQL。读取子句继续配置一条 SQL，
不按调用顺序形成关系运算管道，详见 [目标范围](table-api.md#目标范围与操作顺序)。

FilteredFrom.update/delete 返回 TableMutation<T>（继承 Command<Long>）；TableInsert<T> 保留名称并继承同一实现。
现有 Command<Long> 变量、DAO 返回类型、batch 和默认 runOn 写法均可重新编译使用。
三种写入均可 returning()/returning(path/paths/projection)，复用已有 Query、RowMapper 和 one/oneOrNull。
@FindBy 返回 Query<T> 保持，@DeleteBy 新生成的 helper 返回 TableMutation<T>，可继续链式声明返回结果。

这是实验性公共方法返回类型及生成源码的变更，消费者应连同 KSP 输出重新编译，不承诺旧 JVM 二进制直接替换。
core Statement/Operation、JDBC、数据结构和 schema 不变；自定义 Connector 继续使用既有 RETURNING 能力标记。
one 不限制写入范围，自动提交后的基数/映射异常不会撤销写入；显式事务的异常传播负责回滚。

## DISTINCT 与 OFFSET

From/SelectQuery 新增 distinct()/offset(Int)，保留同一 Query、RowMapper 和 runOn 契约。
不引入分页结果类型或额外 count；原生 SQL 保持原样，不自动拼接分页。
已有限制与结果页基数规则见 [去重与分页](table-api.md#去重与分页)。

Statement.Select 增加带默认值的 offset: Int? 与 distinct: Boolean，物理列构造支持同名参数。
底层消费者和自定义 SQL 后端需重新编译并处理这两个字段；SQL DISTINCT 的排序表达式须存在于输出投影。
JdbcDialect 增加默认 false 的 offsetRequiresLimit，SQLite 设置 true，用无上限 LIMIT -1 支持独立 OFFSET。
Core Planner 的绑定预算与 DISTINCT 输出序号排序一致，输出序号不会重复绑定表达式参数。

带 offset/distinct 的源现在明确拒绝写入；DISTINCT include 必须显式选择关联 key，子查询禁止全局 OFFSET。
普通未分页/未去重的读写、已有 LIMIT 与默认结果映射保持。schema、存储数据、Operation 和 codec 不变。

## 显式插入冲突

TableInsert 增加 onConflict(path)，选择 doNothing() 或 doUpdate { ... } 后返回已有 TableMutation。
计数、returning、one/oneOrNull、batch 与 runOn 的契约保持。incoming(path) 仅在冲突更新块提供，
表示提议插入的值，普通 Path 表示旧行；规则见 [插入冲突](table-api.md#插入冲突)。

Statement.Insert 增加可空 conflict 字段，Expr 增加 Incoming，外部穷尽分支和自定义后端需重新编译并处理新 case。
Capabilities 新增默认 false 的 targetedConflictIgnore / targetedConflictUpdate；未声明的后端在执行前拒绝，
已有普通 CRUD 不受影响。Operation 种类不变，不要求增加新的解释器。
已建表结构与 codec 不变；Table 声明的唯一约束必须与实际数据库一致，不自动增加或迁移约束。

## 通用列值转换

Field/Path 在定义阶段支持 transform(encode, decode)，复用既有 ValueCodec.transform；
Table 返回保留 SQL 能力的 Path，Mapping/Columns 返回 Field。转换函数的含义与原 codec API 相同，
可以使用命名参数按 decode / encode 的阅读顺序书写。详见 [列值转换](codecs.md#定义字段时转换)。

Field.codec 现在是公开只读属性，供 SQL 参数和结果复用。nullable 和 transform 共用定义替换与冻结规则，
保存新返回值，原字段句柄失效。类型转换不会修改物理 schema 或新增数据库迁移。
没有新的 core Value/Expr/Operation、驱动能力或 KSP 注解；既有 column(name, codec) 保持。
消费者应重新编译以使用新的列修饰和 codec getter，KSP helper 使用转换后的 Kotlin 参数类型。

## 表级约束与组合键

Table 新增 primaryKey = PrimaryKey(...) 和 unique(...)，单列 key/unique 参数继续作为简写。
统一的存储元数据为 TableDef.primaryKey: List<ColumnId> 和 uniqueKeys: List<List<ColumnId>>，构造时复制输入。
既有 ColumnDef.primaryKey/unique 是单列约束的归一视图；组合键的组成列不会被标成独立主键或唯一列。
自定义后端应使用表级键元数据生成组合约束；单列/自增的既有列渲染保持。
重建 TableDef 时传入这些键元数据，仅复制 columns 会丢失组合约束；QuerySource 会在连接前拒绝不匹配的注册。

InsertConflict.target 从 ColumnId 扩展为 List<ColumnId>，保留单列构造重载；
TableInsert.onConflict 接受 vararg Path，要求完整匹配键集合。外部 AST 消费方和后端需要适配并重新编译。
Operation、绑定预算、Codec、RETURNING 和事务边界保持；hasMany 仍要求独立唯一的单列父 key。
定义规则见 [表级约束](table-api.md#表级约束)。本次不自动迁移已有数据库内容。

单列可直接用 Path.unique()，返回原句柄，归一为与 unique = true 相同的约束。
它不冻结字段转换，允许 unique().nullable()/transform()；完整 schema 冻结后仍禁止修改。

## 统一结果映射

`Mapping<R>` 现在是由 `mapping<R> { … }` 构造的具体类型。原来的 `object : Mapping<R>()`
迁移为一个保存映射的 `val`，把 `decode(row)` 的构造逻辑放进 `columns` 的尾随 lambda，或传入构造器引用。

```kotlin
val bounds = mapping<TimeBounds> {
    val start = long("start_time").nullable()
    val end = long("end_time").nullable()
    columns(start, end).mapTo(::TimeBounds)
}
```

原来直接传给 `sql(...).rows(...)` 的映射，现在传入这个 `Mapping<R>` 值。
显式 `RowMapper<S, R>` 类型标注迁移为 `Projection<S, R>`。`select(projection)` 和 `sql(...).rows(projection)`
都可以使用由 `columns` 构造的投影。原有 `rowMapper(...)` 和 `projection(...)` 函数也返回 `Projection`。
升级消费者需要重新编译。表默认整行结果通过 `Table.decode(row)` 构造。示例见 [SQL 与 Mapping](mapping.md)。
