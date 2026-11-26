# 完整 Mapping 与参数化 SQL

## Feature

调用方需要一份完整的结果映射定义，同时声明 SQL 输出列、codec 和 DTO 构造。
Mapping<R> 承载这项职责；Columns 留作共享布局基础，手写 SQL 直接接收 Mapping。
参考当前 MyBatis 的 SQL / ResultMap 分工，不依赖 MyBatis，也不扩建复杂查询 DSL。

## Design

- Mapping<R : Any> 复用 Columns<R>，提供 decode(Row<R>) 和缓存的 mapper()；不反射、不需要物理表身份。
- sql(text).bind(value).rows(mapping) 返回已有 ResultQuery<R>；rows(Columns/RowMapper) 保留低层组合入口。
- 普通标量 bind 提供便捷重载，nullable/领域值显式使用 bind(value, codec)；SQL 和参数快照分开保存。
- Operation.RawSql 只持有原生 SQL、TypedValue 参数、可选的具名结果列类型；没有应用模型或执行闭包。
- Db/Transaction 共用既有连接、事务 gate、取消清理；raw SQL 不验证模型 schema，能力与绑定预算在连接前检查。
- SQLite 使用原生参数槽、严格检查绑定完整性；保留原 SQL，不追加 LIMIT、不展开列表或重写查询。
- 驱动按 SQL 输出标签匹配声明列，名称精确匹配且必须唯一；额外未使用列可忽略，零行也验证布局。
- SQLite 入口只执行单条 SELECT/WITH/INSERT/UPDATE/DELETE/REPLACE，拒绝脚本和事务控制。
  词法校验只处理 SQLite 字符串、标识符、注释和语句边界，SQL 语义交给数据库。
- 数据完整缓冲并关闭 JDBC 资源后映射，RETURNING 和查询共用基数；每次终结只执行一次。
- @Query、命名绑定前端、其他 SQL 后端及原生新值类型留待后续明确需求，本轮不预建空接口。

## Acceptance

- [x] Mapping 单独定义列与 DTO 构造，延迟构造完整 mapper，保留 nullable/领域 codec 和冻结/作用域规则。
- [x] 真实 JOIN / 聚合 / CTE 通过参数化 SQL 映射 DTO；无需注册结果或查询涉及的 Table。
- [x] SQL 输出列重排、额外列正确映射，缺列/重复标签/非法 NULL/类型错误明确失败。
- [x] 参数绑定隔离值，缺参/多参在执行前拒绝；预算及不支持能力在连接前拒绝。
- [x] 原生 SQL、查询链和 mapper 不改变写入范围；RETURNING 单次执行，基数先于 DTO 构造。
- [x] 原生 SQL 与单表命令共用显式事务；映射失败回滚，取消/并发/作用域检查与资源关闭保持。
- [x] SQL 注释、引号和分号正确处理，脚本/事务控制拒绝；自定义 Executor 可明确拒绝或实现新入口。
- [x] 两个 consumer 运行、完整 build 与 KSP 编译契约通过，文档标注已实现与待实现范围。

## Tasks

- [x] 核对当前 MyBatis 官方 API，并实现 Mapping 与原生 SQL 执行/映射。
- [x] 补充真实 SQLite consumer、资源/事务/绑定/结果契约验证。
- [x] 更新整体设计与用法，审查后按已有授权 commit + push。

实现：done @ `a2e1778`，已推送至 `origin/master`。

## Verification

2026-10-28，JDK 23：

```sh
env JAVA_HOME=/path/to/jdk-23 \
  ./gradlew build :examples:quickstart:run :examples:manual-table:run --console=plain
```

通过，全库 72 个测试，零失败、零跳过；受影响测试实际执行，未变化任务允许复用缓存。
新增 2 个完整 Mapping 用例、7 个真实 SQL 集成/Executor 契约用例、1 个协议快照用例、
1 个连接前能力/预算用例；原并发事务用例增加 raw SQL gate 验证。
KSP 6 个功能测试的预期编译失败场景从 54 增至 58，覆盖完整 Mapping 的必需实现、返回类型、
字段作用域和 SQL 结果只读边界，名称冲突新增名为 Mapping 的模型。
manual-table consumer 通过 Mapping<UserStats> 执行参数化 LEFT JOIN + COUNT，两个 consumer 均运行通过。

审查：SQL 和参数分离，结果协议不携带领域模型或执行闭包。SQLite 只复用既有 bind/decode/资源 owner，
没有第二套事务；词法边界按官方 SQLite 注释/引号规则核对，SQL 不重写。
自定义 Executor 有默认 UnsupportedFeature，实际 rawSql 能力需显式发布；SQL-only Db 使用空存储 schema。
Mapping<R> 复用列布局但不要求 R 继承框架类型，完整 mapper 延迟初始化。
@Query、具名前端和更多后端/原生值类型尚未实现，当前 API 仍为需重新编译 consumer 的实验性版本。

MyBatis 当前核心 API、3.6.0 release 与独立 Kotlin Dynamic SQL 的核对来源，见 [用法与参考](../../mapping.md#当前-mybatis-的参考点)。
