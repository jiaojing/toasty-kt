# DISTINCT 与 OFFSET

## Feature

补齐单表读取的去重与分页，继续使用纯 Query、显式映射和 runOn。
保持目标范围 → 操作的写入顺序，新增读取修饰不会被静默丢弃后用于更新/删除。

## Design

- From/SelectQuery 提供 distinct()、offset(Int)，仍配置最终 SELECT。
  distinct() 幂等，对最终选中的存储表达式去重；offset 非负，独立于 limit，重复设置以后值为准。
  WHERE/GROUP BY/HAVING/投影/DISTINCT/排序/OFFSET/LIMIT 遵循数据库 SQL 语义，不按调用位置建立管道。
- From 内部直接保存并复制 Statement.Select，避免每次增加子句都传递一长串平行状态，
  不增设公开的 Page/分页结果容器，也不自动执行 count。
- Statement.Select 增加 offset/distinct 默认字段，物理列构造入口保持；Result 的 one/oneOrNull 只收窄 limit，
  保留 offset 与 distinct，因此检查的是所声明结果页的基数。
- SQLite 的单独 OFFSET 用无上限的 LIMIT -1 表达；该常量不占参数槽，OFFSET 值始终绑定。
  PostgreSQL 直接 OFFSET。JdbcDialect 通过一个有默认值的属性表达这项语法差异。
- DISTINCT 排序表达式须出现在 SELECT 中。序列化使用对应输出序号，避免参数表达式在 PostgreSQL 中
  因重复占位符而不再被识别为同一个投影；Planner 按实际绑定计数，不重复计算这部分参数。
- include 先对父查询分页再读子表。DISTINCT 父投影必须显式选择父 key，DISTINCT 子投影必须显式选择 foreign key；
  禁止自动补 key 改变原去重结果。子查询仍禁止全局 limit/offset，批量计划层同样验证。
- 带 distinct/offset（包括 offset(0)）的源不能生成更新或删除；普通纯 where 目标仍可复用。
- 去重发生在 codec/领域映射前，遵循数据库存储值、空值和 collation 规则，不以 DTO.equals 去重。
  不提供 DISTINCT ON、管道子查询或每父分页。

## References

- [SQLite SELECT](https://www.sqlite.org/lang_select.html)：DISTINCT、LIMIT/OFFSET 语义与负 LIMIT 的无上限行为。
- [PostgreSQL SELECT](https://www.postgresql.org/docs/18/sql-select.html)：DISTINCT、输出列排序和分页。
- 本地 Exposed SQLiteDialect.queryLimitAndOffset / FunctionProvider，及 Ktorm Query.offset/limit/selectDistinct：
  核对方言与基础 API 的组织，保留本库独立 limit/offset 和单一 select 入口。

## Acceptance

- [x] SQLite/PostgreSQL 验证独立 OFFSET、LIMIT 组合、零行/零上限/越界、稳定排序与分支复用。
- [x] DISTINCT 标量/多列/NULL/计算/聚合与 RowMapper 保持，排序和实际参数顺序正确。
- [x] one/oneOrNull 在去重和分页后检查基数，preview 与执行一致，无额外 count 或内存去重。
- [x] include 的父分页、显式 key 去重和子批处理正确，可能改变去重含义的隐藏 key 与全局子分页连接前拒绝。
- [x] 非法值、未选排序表达式、有界写入与绑定预算连接前失败；独立消费、KSP 与全量回归通过。
- [x] 文档、审查和按授权 commit/push 完成，记录交付 SHA。

## Verification

- JDK 23 下 `./gradlew build :examples:quickstart:run --console=plain` 通过，159 项测试，0 failure/error/skipped。
- 两驱动新增 3 项共享契约（共 6 项）：独立 offset/limit/基数、存储值 DISTINCT/NULL/多列/表达式/聚合、
  父分页和显式 key 的 DISTINCT include；与原生 SQL 的相同 RowMapper 对照。
- runtime 新增实际绑定预算契约，验证 DISTINCT 输出序号排序只绑定一次、OFFSET 占一个参数槽；
  既有契约补齐负 offset、未选排序、有界写入、全局子 OFFSET 和隐藏 key 的 I/O 前拒绝。
- quickstart 的 pendingUserIds 展示真实待办用户去重分页，Alice 的多个待办不会挤占 Bob 的下一页位置。
  KSP 的真实编译 consumer、无 KSP / 有 KSP 的两个独立 Maven 工程验证新 API、SQLite 独立 offset 与 PG 纯 preview。
- 最后在多列 DISTINCT 契约加入明确返回行数断言，避免 toSet 掩盖重复行；两驱动各一项定向复验通过。

## Review

- 保持目标 → 操作与单条 SQL 构造语义，新增修饰均通过 Statement.Select.copy 保留，
  没有增加分页容器、自动 count、集合式 Query、关系运算管道或新的执行入口。
- DISTINCT 对选中存储值生效，SQL NULL 与领域映射分开；排序使用已选输出序号，
  共享验证、参数序列与 Planner 预算一致。普通未去重的排序行为保持。
- 父 OFFSET 与单行探测、include 复制语句时保留；子全局分页在模型与计划层均拒绝。
  DISTINCT key 必须由调用者明确选出，禁止自动补列改变去重结果。
- SQLite 的无上限 LIMIT -1 只在方言层出现，不是用户值、不额外绑定；PG 原生 OFFSET。
  单独 offset 和 limit 可交换，重复设置覆盖，操作范围不会被读取修饰静默改变。
- 测试验证实际结果、调用前拒绝和参数预算，不为类名或方法排版增加镜像测试；
  没有修改 schema、存储 codec、事务所有权或原生 SQL 文本，底层源码迁移已记录。
- 修改文档的本地链接与 diff 检查通过。

## Delivery

- 实现提交：`59f6915`，已推送至 origin/master。
- 全量构建、159 项测试、quickstart 与最终两驱动多列去重定向复验通过。
