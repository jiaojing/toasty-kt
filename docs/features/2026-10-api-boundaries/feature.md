# 收敛查询、映射与写入的 API 边界

## Feature

现有 map(RowMapper) 同时改变 SQL 投影，普通 map 则只做结果转换；生成 Query 还为投影后继续写入保留泛型转发。
按 [整体设计](../../design.md) 固定阶段边界，让单表操作、结果映射和有限关系加载具有可预测的职责。

### Scope

本轮交付整体设计和第一步 API 收敛：显式 select、纯 map、投影后只读、生成 Query 简化、关系读取迁移。
参数化 SQL 和 @Query 明确为后续独立交付，本轮不制造尚无后端支撑的公开接口。
保留现有 Operation / Connector、单表 CRUD、RETURNING、事务和批量 has-many 的行为保证。

### Constraints

实验性公开 API 允许不兼容收敛，仓内所有 consumer 一并迁移，文档给出替换方式。
继续使用 KSP2 + KotlinPoet 和可独立使用的手写 Table；生成 API 不形成第二套执行实现。

## Acceptance

- [x] select 决定 SQL 投影，select(mapper) 只读取显式列；连续 map 保持同一 SQL、参数和投影。
- [x] 投影/映射后无法调用 where / orderBy / limit / update / delete；编译失败 consumer 验证。
- [x] 生成 Query 不再携带结果类型变量或转发 select/map；常用过滤、排序、分页和更新 API 继续编译。
- [x] 父子过滤、排序、分页先于 select/include；投影后的 include 仍隐藏补选关联键，按父分页批量加载。
- [x] 单表读写、NULL/未赋值、结果基数、RETURNING 不重复写入及事务回滚继续通过真实 SQLite 验证。
- [x] KSP 名称冲突、非法模型、增量修改/删除继续通过；两个 consumer 编译并运行。
- [x] 更新整体设计、当前 API 文档和迁移说明，明确 SQL/@Query 尚未实现。

## Tasks

- [x] 整体设计明确 DSL / SQL / mapper / KSP / 关系和后端的边界及推进顺序。
- [x] 收敛查询阶段、ResultQuery 和 KotlinPoet 生成类型。
- [x] 迁移两个 consumer、关系加载和文档，补充有实际语义的编译/行为验收。
- [x] 审查边界与兼容迁移，运行验证并按已有授权 commit + push。

实现与整体设计：done @ `734d229`，已推送至 `origin/master`。

## Verification

2026-10-28，JDK 23：

```sh
env JAVA_HOME=/path/to/jdk-23 \
  ./gradlew :toasty-model:test :toasty-ksp:test :examples:quickstart:test \
  :examples:quickstart:run :examples:manual-table:run --console=plain
env JAVA_HOME=/path/to/jdk-23 \
  ./gradlew build --console=plain
```

受影响测试实际执行并通过，随后完整 build 通过；全库 57 个测试，零失败、零跳过。
KSP 仍为 6 个功能测试，预期编译失败场景由 32 个增加到 46 个，覆盖投影/映射后的能力边界。
已有投影集成测试扩展为比较连续 map 与未映射读取的相同 Statement，确认过滤、排序及列布局不变。
原有基数、NULL、RETURNING、取消/回滚及父子隐藏键用例迁移后继续通过。
两个真实 SQLite consumer 完成 CRUD、快照更新和批量关系读取；生成器增量修改、删除及名称冲突继续通过。

审查：Operation / Connector / runtime / SQLite 协议未变。KSP 只移除结果泛型与 select/map 转发，
保留过滤构造和字段更新 builder。公共 API 为显式不兼容收敛，替换方式见 [迁移说明](../../table-api.md#迁移说明)。
直接 SQL、@Query、其他后端和自动关系管理未作为本轮已支持能力。
