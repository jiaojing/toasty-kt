# Table、Query 与 DAO

Table<T> 绑定存储定义和默认的 Row<T> → T 构造，T 为普通 Kotlin 类型，不要求 data class 或框架基类。
以下示例只使用已有 Long/String/Boolean 存储类型，领域类型通过 codec 显式转换。

```kotlin
data class Team(val code: String, val name: String)

object Teams : Table<Team>("team") {
    val code = string("code")
    val name = string("name")
    override val primaryKey = PrimaryKey(code)
    override fun decode(row: Row<Team>) = Team(row[code], row[name])
}
```

Table 继承 Columns<T>，字段为物理 Path<T, V>。原生 SQL 的结果标签通过 `mapping { … }` 声明为逻辑 Field。
column(name, codec) 支持 nullable 与领域 codec。默认映射在首次构造查询时、所有字段初始化后延迟构建。
schemaOf / definition / 查询构造会冻结列定义；冻结后追加列、重复列名、非法主键或 codec/schema 不一致明确失败。
Table 不要求主键；decode 定义其默认结果类型。

基础类型统一使用简写，可空性使用定义阶段的链式修饰：

```kotlin
val timestamp = long("timestamp_ms")
val uid = long("uid").nullable()
val duration = int("duration")
val trace = string("trace").nullable()
val ratio = double("ratio").nullable()
val attachment = bytes("attachment").nullable()
val enabled = boolean("enabled")
```

Table 返回物理 Path，nullable() 保留过滤和赋值能力。具名结果和 Columns 使用同样的写法声明逻辑 Field。
Table 的简写支持 key/unique，long/int 还支持 auto；nullable() 保留唯一约束和列顺序，并同步 schema 的空性。
主键/自增列不允许转为可空。schema、完整 mapping 或字段投影一旦捕获定义，不能再改变对应声明；
修饰前的旧句柄失效，因此直接把返回值保存在属性中。

int() 使用现有 IntCodec：Kotlin 类型为 Int，存储仍为 LONG，解码检查 Int 范围，不引入数据库 INT 迁移。
时间、UUID、JSON、枚举和其他领域类型有存储/序列化选择，继续显式 column(name, codec)，也支持链式 nullable()。
旧 column(name, codec.nullable()) 仍然有效。
单列唯一约束可写为 string("email").unique()，也可继续链式 nullable()/transform()。

定义时可用 string("type").transform(decode = FlowType::valueOf, encode = FlowType::name) 将字段改为领域类型，
也可转换主键和可空列。Table 保留物理 Path 能力，具名结果和 Columns 保留逻辑 Field；
名字、存储表示和约束保持，旧句柄失效，冻结后禁止转换。
字段的只读 codec 可供 SQL bind/rows 复用，组合次序见 [列值转换](codecs.md#定义字段时转换)。

## 表级约束

主键在 Table 上统一声明，单列和组合主键使用同一个 PrimaryKey：

```kotlin
object Balances : Table<Balance>("balances") {
    val accountId = long("account_id")
    val crypto = string("crypto")
    val amount = long("amount")
    override val primaryKey = PrimaryKey(accountId, crypto)
    override fun decode(row: Row<Balance>) = Balance(row[accountId], row[crypto], row[amount])
}
```

使用独立自增主键、业务字段组成唯一键时，在 Table 定义内写：

```kotlin
val id = long("id", auto = true)
val accountId = long("account_id")
val crypto = string("crypto")
override val primaryKey = PrimaryKey(id)
init { unique(accountId, crypto) }
```

既有 key/unique 列参数是单列约束的简写，归一到同一份 TableDef.primaryKey/uniqueKeys。
同一个表只能有一个主键；显式主键与既有 key 标记冲突时失败。
唯一约束可以有多组；每组要求非空、字段不重复，重复的表级声明会被拒绝。
与既有单列简写相同的约束会归一去重，不重复生成 DDL。
约束只接受本 Table 当前声明的物理列。PrimaryKey 与表级 unique(...) 在列完成 transform/nullable 后声明，
捕获后冻结对应字段；列上的 unique() 保留继续修饰的能力。
schema 冻结后禁止新增或更换约束；不能借用另一个同名 Table 实例的 PrimaryKey。

单列优先使用链式定义：

```kotlin
val email = string("email").unique()
val externalCode = string("external_code").unique().nullable()
```

unique() 幂等，不改变字段类型、codec 或顺序；组合唯一约束使用前面的表级 unique(a, b)。

主键的所有列必须非空；auto 仅用于单列整数存储主键，组合主键不提供自增。
唯一约束中的 SQL NULL 采用后端默认的 NULLS DISTINCT 语义，含 NULL 的组合可以重复。
组合键表示整个列集合唯一，不表示其中任何一列单独唯一。
createSchema 用相同元数据生成 PRIMARY KEY/UNIQUE；已存在的数据库约束仍由应用迁移和管理。

## 独立构造

```kotlin
val query: Query<Team> = from(Teams).select()
    .where { code eq "dev" }
    .orderBy { name.asc() }
    .limit(20)

val same = Teams.select().where { code eq "dev" }
```

from(table) 不绑定数据库，可以直接按默认映射读取，也可以添加过滤、排序、limit/offset 和 distinct。
`select()` 读取完整默认模型。`select(Teams.name)` 和 `select { name }` 都直接返回列的 Kotlin 类型。
`select(first, second, …)` 返回类型化 `Row`。`select(expression, …) { row -> … }` 同时选列表达式和构造结果，`select(projection)` 使用已有的投影。
投影查询仍能 where/orderBy/limit/offset/distinct/groupBy/having，但没有 update/delete。
每次构造返回新值，查询分支不会相互修改。字段、谓词、排序和赋值必须属于正确的表根。

```kotlin
val query: Query<TeamSummary> = Teams.where { code eq "dev" }
    .select(Teams.code, Teams.name) { row ->
        TeamSummary(code = row[Teams.code], name = row[Teams.name])
    }
```

Row 只允许读取声明过的列。未选列、布局混用、非法 NULL 和存储值类型错误明确失败。
Query<R> 的公共执行契约只包含结果类型。构造阶段的 From/SelectQuery 保留表字段作用域，
因此无需在 DAO 的返回类型中暴露这些泛型。

## 目标范围与操作顺序

推荐按“目标范围 → 操作 → 结果 → 执行”组织代码：

```kotlin
val target = Users.where { id eq userId }
val user = target.select().oneOrNull().runOn(database)
val affected = target.update { it[enabled] = false }.runOn(database)
val removed = target.delete().returning().oneOrNull().runOn(database)
```

范围、写入和 returning 都是不可变描述；复用同一 target 不缓存数据，分支之间不修改彼此的条件。
表上的 where 返回 FilteredFrom，提供 update/delete 入口。update 固定目标与赋值，delete 固定删除目标。
操作生成后，返回的 TableMutation 用于执行或配置 returning。
读取选择投影后仍可以配置 SQL 子句，但不再提供 update/delete。

DSL 填写一条 SQL 的子句，不按调用顺序建立关系运算管道：

```kotlin
from(Users).orderBy { id.asc() }.limit(10).where { enabled eq true }
// 与以下写法生成相同 SQL：先由 WHERE 过滤，再由 ORDER BY / LIMIT 选择结果。
Users.where { enabled eq true }.orderBy { id.asc() }.limit(10)
```

where 始终过滤源行，having 始终过滤聚合结果；select 后的 where 仍引用 Table 表达式。
多次 where/having 用 AND 合并，orderBy 按调用顺序追加排序优先级，limit/offset 后一次覆盖前一次，distinct() 幂等开启。
更新块中同一列重复赋值也采用后值覆盖。SQL 真正的执行计划由数据库优化器决定。
需要“先截取再过滤”、多层聚合、投影后按新关系继续查询时，直接写 SQL 子查询。

## 单表条件

```kotlin
val page = Users.where {
    (id gt afterId) and (enabled eq true) and name.like("Alice%")
}.orderBy { id.asc() }.limit(100)

val needsReview = Todos.where {
    ((done eq false) and note.isNotNull()) or title.like("urgent!_%", escape = '!')
}
```

eq/neq、gt/gte/lt/lte、between(lower, upper)、inList/notInList、isNull/isNotNull 可用于读取和普通 update/delete。
between 包含两个端点。and/or 为 Kotlin infix，组合时显式加括号；!predicate 对完整谓词取 SQL NOT。
比较使用列的存储表示与数据库排序规则，BOOLEAN/BYTES 不提供范围比较。
尤其 TEXT BigDecimal/时间 codec 仍按文本比较，不能从 Kotlin 值类型推断数据库的数字/时间语义。

eq(null) 转成 IS NULL，neq(null) 转成 IS NOT NULL；其他比较拒绝 NULL 右值。
普通 neq/NOT/IN 继续采用 SQL 三值逻辑：NULL 不等于普通值，也不会因 NOT 自动变成匹配；
notInList(listOf(value, null)) 可能匹配不到任何行。空 inList 恒假，空 notInList 恒真，包括 nullable 列。

like 仅用于 String/String? 列。% 和 _ 是 SQL 通配符，默认反斜线转义；可指定单个非 NUL Unicode Char，
模式与转义符都通过参数绑定。需要字面量 _ 时用 `name.like("A!_%", escape = '!')`。
大小写与 collation 采用后端规则，不承诺 SQLite/PostgreSQL 的大小写行为一致。
它接收 SQL 模式；对任意用户输入做字面量搜索时，由调用方转义模式中的通配符。

所有条件保留 SQL/参数的构造边界；没有 I/O，也没有在内存里执行这些过滤。
新表达式的参数计入普通查询和 include 子查询的绑定预算。

## 去重与分页

```kotlin
val query = Todos.where { done eq false }
    .select { userId }
    .distinct()
    .orderBy { userId.asc() }
    .offset(40)
    .limit(20)

val userIds: List<Long> = query.runOn(database)
```

DISTINCT 作用于最终 SELECT 的所有存储表达式，在 OFFSET/LIMIT 前去重。
完整默认模型若包含唯一 id，distinct() 通常不会合并记录；只按某些值去重时，显式 select 必要字段。
SQL NULL 在去重中合并；值比较、文本 collation、JSONB/TEXT 等表示遵循后端存储规则。
应用 codec 和投影映射在 SQL 去重后解码，结果不再按 Kotlin equals 额外去重。

DISTINCT 查询的排序表达式必须出现在投影中，未选择的排序列在连接前拒绝；
计算列建议保存并复用同一表达式句柄。预览中 DISTINCT 排序可能显示为 ORDER BY 1 等输出序号，
其含义是按该投影排序，避免参数表达式重复绑定后在 PostgreSQL 中被认为是另一表达式。
只做整行 SELECT DISTINCT，本轮不提供 DISTINCT ON。

limit/offset 都接受非负 Int，可以独立设置，调用先后不改变 SQL 含义。
重复 limit 或 offset 后值覆盖，distinct() 重复调用保持开启；查询分支互不修改。
单独 offset 在 PostgreSQL 中直接生成 OFFSET，在 SQLite 中使用无上限的 LIMIT -1 OFFSET；
用户值全部绑定，-1 是方言语法常量，不是额外参数。

```kotlin
val page = Users.select().orderBy { id.asc() }.offset(20).limit(10)
val users = page.runOn(database)
val exactlyOne = page.one().runOn(database) // 检查这一页是否恰好一行
```

稳定选页需要显式排序，并在必要时加入唯一列作为同值排序的最后一项。
结果仍为普通 List，不生成分页容器，不附带 count。
one/oneOrNull 保留 distinct/offset，只对 limit 做至多两行的探测；零上限、越界 offset 形成零行结果。
原生 SQL 不自动拼接这些子句，应在 SQL 中写明分页与去重。

include 先对父记录分页再读取子记录。DISTINCT 父投影须显式选择父 key，DISTINCT 子投影须显式选择 foreign key；
缺少 key 时明确拒绝，避免自动补隐藏列改变去重结果。子查询不接受全局 limit/offset。
带 distinct/offset 的 From 不能再用于 update/delete，包括 offset(0)，保持读取修饰与写入范围的边界。

## 聚合与计算投影

普通列 Path 和计算值都是带 codec 的 Expression，复用同一种投影和 Row。原生 SQL 的结果标签使用逻辑 Field。
别名只在 SELECT 输出时声明；过滤、HAVING 和排序使用原表达式。

```kotlin
val recordCount = Snapshots.count().alias("record_count") // COUNT(*)，Long
val query = Snapshots.where { timestamp.between(start, end) }
    .select(Snapshots.crypto, recordCount) { row ->
        CryptoCount(crypto = row[Snapshots.crypto], count = row[recordCount])
    }
    .groupBy(Snapshots.crypto)
    .having { recordCount gt 1L }
    .orderBy { recordCount.desc() }

val result = query.runOn(database)
```

Table.count() 表示 COUNT(*)；column.count() 表示 COUNT(column)，忽略 SQL NULL。
两者都返回非空 Long，空集为 0。column.min()/max() 保留源 codec，返回可空类型；
不分组时，空集和全 NULL 集合均返回一行 NULL；分组空集返回零行。

```kotlin
val start = Pnls.timestamp.min().alias("start_time")
val end = Pnls.timestamp.max().alias("end_time")
val result = Pnls.where { accountId eq account }
    .select(start, end) { row -> TimeBounds(start = row[start], end = row[end]) }
    .one().runOn(database)
```

MIN/MAX 接受整数、浮点、文本、原生 decimal/日期/时间存储类型，结果沿用源 codec。
TEXT codec 的极值仍是数据库文本顺序，不会自动转换成数字。BOOLEAN/BYTES/UUID/JSON 极值本轮不提供。
SUM/AVG/除法暂不提供，避免把不同数据库的数值扩宽和精度规则伪装成相同 Kotlin 返回类型。

GROUP BY 本轮只接收物理列，可传多列。计算投影可以引用这些分组列；计算分组键使用原生 SQL。
多次 groupBy 追加列，多次 having 用 AND 组合；where 过滤输入行，having 过滤分组结果。
分组之外的列不允许出现在 SELECT/HAVING/ORDER BY 的非聚合部分，WHERE 和赋值不允许聚合，禁止嵌套聚合。
include 不接受聚合或分组的父/子查询，避免自动补关联 key 改变统计含义。
聚合没有新的执行入口：one()/oneOrNull()/limit 的既有语义不变。

```kotlin
val next = (Counters.value + 1L).alias("next_value")
val projected = Counters.select(Counters.id, next).runOn(database)

Counters.where { value lt ceiling }.update {
    it[value] = value + 1L
}.runOn(database)
```

加减乘仅对 Number/Number? 表达式开放，支持数值字面量和同根的数值表达式。
运算要求相同数值存储类型，保留左侧 codec，空值传播；非空列不能接收可空表达式。
使用 NativeBigDecimalCodec 时是数据库 numeric 运算，BigDecimalCodec 的 TEXT 表示不提供算术。
整数溢出、浮点精度和后端错误遵循数据库规则；解码继续拒绝意外存储类型、越界 Int 和非有限浮点值。
需要多项计算投影时用 alias 区分字段名；Row 按选中的表达式句柄读取，不能重新创建一个同名表达式代替它。
列间 eq/neq/gt/gte/lt/lte 与字面量比较使用相同 SQL 三值逻辑，可比较非空与可空列。

表达式更新生成 SET column = expression，在数据库中计算，不先读取 Kotlin 对象再写回。
表达式适用于已有 batch 和显式事务；INSERT VALUES 不允许引用源表列。
从排序、limit 或 groupBy/having 的源构造 bulk update/delete 会明确拒绝。

## 显式执行

```kotlin
val teams = database.run(query)
val names = teams.map { it.name } // 普通 Kotlin

val teams2 = query.runOn(database)
val team = query.one().runOn(database)
val maybe = query.oneOrNull().runOn(database)
```

Query 没有 map/iterator/Sequence 或执行结果缓存；每次 runOn 都是新执行。
Query<T> 是 Command<List<T>>，默认运行返回列表。
one() 构造 Command<T>，要求恰好一行；oneOrNull() 构造 Command<T?>，允许零或一行，多行都失败。
这两个方法没有 I/O，基数在 runOn / Database.run 时、领域构造之前检查。
结构化 SELECT 可最多探测两行；需要第一行时显式 limit(1)。原生 SQL 不自动追加 LIMIT。
一行 nullable 值可以为 null，无行仍由基数契约处理。

## 写入

```kotlin
val team = insertInto(Teams) {
    it[code] = "dev"
    it[name] = "Development"
}.returning().one().runOn(database)

val changed = from(Teams).where { code eq team.code }
    .update { it[name] = "Engineering" }
    .runOn(database)

val deleted = Teams.where { code eq team.code }.delete().runOn(database)
```

Teams.insert 是 insertInto 的简写。update/delete 需要显式 where，整表写入可以直接用原生 SQL。
普通 insert/update/delete 是 Command<Long>，由 Database.run 执行。
Table 写入保留 TableMutation<T> 的结果配置能力，同时仍可作为 Command<Long> 使用。
insert/update/delete 的 returning() 使用默认 Table 映射；returning(path) 返回标量，
returning(paths...) 返回 Row，returning(projection) 返回显式 DTO 或映射结果。
本轮 RETURNING 只选择物理列，计算表达式、别名和聚合返回使用原生 SQL。

```kotlin
val updated = Users.where { id eq userId }
    .update { it[enabled] = false }
    .returning()
    .oneOrNull()
    .runOn(database)

val removedName = Users.where { id eq userId }.delete()
    .returning(Users.name).oneOrNull().runOn(database)
```

UPDATE 返回写入后的值，DELETE 返回被删除记录的值；零行返回空列表。
RETURNING 不限制写入范围、不重复执行；one/oneOrNull 对完整返回结果检查基数，不添加 LIMIT。
自动提交的写入不会因为后续基数/映射异常而撤销；需要异常时整体回滚，应放入显式 transaction 并让异常传播出回调。
未赋值和显式 NULL 分开；缺少必填值在获取连接前拒绝。返回能力不支持时在连接前失败。
普通计数写入继续支持 batch；返回行的写入不进入 batch。
带 orderBy/limit/offset/distinct/groupBy/having 的源禁止 bulk update/delete，避免读取限制被静默丢弃。
默认模型是快照，后续 update 不修改旧值。

## 插入冲突

主键或唯一约束可作为明确的冲突目标：

```kotlin
val insert = Teams.insert {
    it[code] = "dev"
    it[name] = "Development"
}

val affected: Long = insert.onConflict(Teams.code).doNothing().runOn(database)

val team: Team = insert.onConflict(Teams.code).doUpdate {
    it[Teams.name] = incoming(Teams.name)
}.returning().one().runOn(database)
```

onConflict 只选择目标；必须选择 doNothing 或 doUpdate 后才成为可执行 Command。
doUpdate 必须显式赋值，未指定字段保留旧值；没有自动覆盖全部插入字段的默认行为。
更新中普通 Path 引用存储值，incoming(path) 引用本次提议的插入值，支持同根计算和 nullable/领域 codec。
incoming 只能用于冲突更新赋值；即使将表达式保存到外部，普通 SELECT/INSERT/UPDATE/DELETE 也会在连接前拒绝。
新增更新常量按 SQL 出现顺序绑定，incoming 引用自身不占新的参数槽。

| 分支 | 默认运行结果 | RETURNING |
| --- | --- | --- |
| 插入成功 | 1 | 插入后的行 |
| 冲突并更新 | 1 | 更新后的行 |
| 冲突并忽略 | 0 | 零行；oneOrNull 为 null，one 抛 RecordNotFound |

忽略不会返回已有行，也不会补发 SELECT。DAO 的 getOrAdd 可以在返回 null 时显式读取；
这是第二条语句，遵循所处事务的隔离级别。示例见 UserDao.getOrAdd / upsert。
可空唯一列采用数据库的 NULL 规则，NULL 不被当成相同冲突键。
未提供的可空插入列在 incoming 中为 SQL NULL，自动生成字段使用数据库提议的生成值。

PostgreSQL/SQLite 通过一条原生 ON CONFLICT 语句完成写入；只有指定目标由该分支处理，
其他实际发生的约束错误仍传播。目标必须完整匹配 Table 声明的主键或唯一约束，所有字段必须属于同一 Table。
普通批写和显式事务可以复用此命令，RETURNING 仍禁止进入批写。
不支持指定键冲突契约的 Connector 在 I/O 前抛 UnsupportedFeature，不用先查后写模拟。
组合目标直接传入所有列：

```kotlin
insert.onConflict(Balances.accountId, Balances.crypto).doUpdate {
    it[Balances.amount] = incoming(Balances.amount)
}.returning().one().runOn(database)
```

列集合必须完全一致，目标顺序可以不同；部分键、多出列、重复列和空目标在取得连接前拒绝。
条件更新和 MySQL 的任意唯一键冲突入口仍按需评估。
冲突插入至少显式提供一个插入字段；空赋值的 DEFAULT VALUES 插入继续使用普通 insert。

## DAO 与事务

```kotlin
class TeamDao(private val database: Database) {
    suspend fun get(code: String): Team? =
        Teams.where { Teams.code eq code }.oneOrNull().runOn(database)
}

database.transaction { tx ->
    val teams = TeamDao(tx)
    // 其他 DAO 使用相同 tx，且构造器仍只依赖 Database
}
```

Database 是统一前端，复用 runtime 的 Db / Transaction，不另持有 JDBC 连接。
事务回调传入 Database 类型的作用域句柄。事务内使用该句柄，父句柄、过期、并发和嵌套调用均明确拒绝。
不提供隐式事务路由。结果在 JDBC 资源关闭后解码；显式事务中的解码失败或取消会回滚。
SQL-only 可使用 Database(connector)，结构化查询需要 Database(schemaOf(...), connector)。

完整 consumer 见 [UserDao](../examples/quickstart/src/main/kotlin/toasty/example/Dao.kt)。
KSP 仅生成列上的辅助扩展；不使用生成器时可直接写 Table.where 等同一套 DSL，DAO 组织方式相同。
可选便捷生成见 [KSP](ksp.md)，SQL 结果 DTO 见 [Mapping](mapping.md)。
