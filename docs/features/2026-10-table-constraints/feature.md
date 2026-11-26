# 表级约束与组合键

## Feature

以表级定义表达主键和唯一约束，支持组合主键、组合唯一键和多列 onConflict。
Table、存储 schema、建表、校验与 SQL 共用同一份键元数据，继续使用普通 DAO 和显式 runOn。

## Design

- Table 提供 override val primaryKey = PrimaryKey(a, b) 与 init { unique(a, b) }。
  单列 key/unique 参数作为既有简写保留，归一到 TableDef.primaryKey / uniqueKeys。
  ColumnDef 的单列标记是归一后的兼容视图，组合键不把其中的列标成独立唯一。
- 列先完成 transform/nullable，再声明约束。约束检查声明归属和重复列，捕获后冻结对应字段；
  PrimaryKey 还绑定定义实例，不能借用另一个同名表的键。schema 冻结后禁止新增或更换约束。
- 主键不能为空列，组合主键不允许 auto；自增仅用于单列 LONG 主键，保留 SQLite 的内联 INTEGER PRIMARY KEY AUTOINCREMENT。
  单列约束保留原 DDL，组合约束生成表级 PRIMARY KEY/UNIQUE；不修改或迁移已有数据库。
- onConflict(vararg paths) 必须完整匹配声明的键，列集合相同即可，顺序不影响唯一身份。
  空目标、重复、跨表、缺少/多出组成列在 I/O 前拒绝。更新、incoming、RETURNING、批写与事务契约保持。
- QuerySource 同时验证列与键元数据，避免注册了不同组合约束的同形列 schema。
  hasMany 仍使用单列 key，组合键的单个组成列不自动满足独立唯一要求。
- 不扩展通用索引、外键、命名/部分/表达式约束、联合关联 key 或自动迁移。

## Acceptance

- [x] Table/核心元数据校验归属、快照、重复、空值、自增及冻结，旧单列写法保持。
- [x] PostgreSQL/SQLite 原生建表、组合主键与唯一键、反序冲突目标、NULL、非目标冲突、RETURNING 正确。
- [x] 组合键批写、显式事务回滚和双连接竞争通过，绑定顺序与能力预算保持。
- [x] 关联拒绝非独立唯一的组合键组成列；schema 元数据不匹配在连接前失败。
- [x] quickstart、KSP、有/无 KSP 的独立消费与完整构建通过，文档审查并提交推送。

## Verification

- JDK 23 下 `./gradlew build :examples:quickstart:run --console=plain` 通过；200 项测试，0 failure/error/skipped。
- 新增两项 core 约束契约，验证输入快照、单列归一视图、完整键集合识别、重复/未知列、可空主键和组合自增拒绝。
- 新增四项模型契约，验证当前字段归属、列冻结、约束新增失败无部分改变、PrimaryKey 实例归属、
  getter 与 schema 快照、组合主键/唯一约束注册不匹配和组合键部分列作为关联 key 的拒绝。
- 五项新增共享契约在 SQLite/PostgreSQL 共运行十项：组合主键 CRUD/领域值/反序冲突，
  自增 id 加业务组合唯一键，含 NULL 的组合唯一键，批写与事务原子性，双连接竞争和无丢失递增。
  两驱动均通过真实 createSchema 建表，原生 SQL 的 NULL 主键写入被数据库拒绝。
- runtime 的非法目标契约补齐空目标、重复列和未声明的超集；原参数预算与 returning 能力契约继续通过。
- quickstart 使用表级主键与唯一约束；KSP 的领域类型编译契约包含表级声明和多列冲突目标。
  有/无 KSP 的独立 Maven 工程原生运行组合唯一更新，并验证无连接的 PostgreSQL preview。

## Review

- TableDef 的键列表是归一后的事实来源，单列 ColumnDef 标记由它们导出；表级 DDL、冲突校验和关联唯一性使用同一元数据。
  组合键组成列不会被当成独立唯一，QuerySource 同时比较列与键，阻止同形但约束不同的注册。
- PrimaryKey 捕获本定义的当前物理列并保留实例归属；唯一约束先验证/注册再冻结，失败不产生半个声明。
  schema 只冻结一次，后续主键定义变化明确失败；同列 getter 形式可复用同一快照。
- 单列自增的原 DDL 保持，组合约束追加表级 PRIMARY KEY/UNIQUE；所有主键列保持 NOT NULL。
  输入集合已复制，空列、重复列、外来列、可空主键和组合自增在 I/O 前拒绝。
- 多列 target 仅增加标识符，不新增参数或 Operation。语义继续下推一次原生 ON CONFLICT，未模拟先查后写。
- 未引入通用索引/外键/迁移、联合关联或新数据库适配；外部 AST/TableDef 使用方的适配与重编译要求已记录。
- 参考 Exposed 当前的表级 PrimaryKey 结构；本项目的 unique 是唯一约束入口，名称与 Exposed 的 uniqueIndex 不同。

## References

- [Exposed PrimaryKey](https://github.com/JetBrains/Exposed/blob/main/exposed-core/src/main/kotlin/org/jetbrains/exposed/v1/core/Table.kt)：表级主键组织参考。
- [SQLite CREATE TABLE](https://www.sqlite.org/lang_createtable.html)、[UPSERT](https://www.sqlite.org/lang_upsert.html)。
- [PostgreSQL INSERT](https://www.postgresql.org/docs/18/sql-insert.html)：唯一索引推断与原子冲突处理。

## Delivery

- 实现提交：`42b585b`，已推送至 origin/master。
- 200 项测试、quickstart、KSP 与有/无 KSP 的独立消费工程全部通过。

## 单列声明改进

- 单列唯一约束使用 string("email").unique()，quickstart 移除对应 init 块；组合约束继续使用表级 unique(a, b)。
- unique() 是既有单列约束的便利修饰，返回当前 Path，幂等且保留 nullable/transform 的链式能力。
  验证当前声明归属和 schema 冻结，复用同一份键元数据、DDL 与冲突目标校验。
- KSP 的领域值声明使用 unique().transform()，新增声明契约覆盖幂等、空值/转换组合、外来字段与冻结。
- 完整构建与 quickstart 通过，201 项测试，0 failure/error/skipped；PostgreSQL/SQLite、KSP 与独立消费契约保持。
- 改进实现提交：`333ac74`，已推送至 origin/master。
