# 模型更新与批量关系读取

## Feature

生成模型提供 Toasty 风格的字段更新 builder。手写 Table 与生成模型都能按单列键声明 has-many，
先分页读取父记录，再批量读取子记录，显式映射为领域 DTO。以现有 Users/Todos 为可运行 consumer。

## Acceptance

- [x] 生成查询支持 update().字段(value).exec(tx)，过滤、排序/limit 防护和旧对象快照语义保持不变。
- [x] 更新 builder 不可变，未赋值与显式 null 分开；错误类型和生成名称冲突由真实编译验证。
- [x] IN 支持参数绑定、空集合和 SQL NULL 语义，错误类型/跨根在执行前拒绝。
- [x] 手写 Table 和 KSP 查询共用 hasMany/include/map，父/子投影可以省略内部关联键。
- [x] 单批预算内加载父子只执行两条 SELECT；空父结果跳过子查询，超预算按去重键分批。
- [x] 父记录 order/limit 保持原语义；子查询全局 limit 明确拒绝；空关系返回空列表。
- [x] 单行终结在调用任何领域 mapper 前检查父记录条数。
- [x] 多步读取持有同一连接，Db 调用使用事务，已有 Transaction 复用；失败/取消仍关闭或回滚。
- [x] schema/能力/绑定预算不合法在取得连接前失败，Operation 不携带模型或用户闭包。
- [x] clean build、原有测试、新的真实 SQLite/编译测试和两个示例通过。

## Tasks

- [x] 固定更新、关系元数据、批量计划及一致性边界。
- [x] 实现并验证生成更新 builder。
- [x] 实现并验证 IN、批量读计划、hasMany/include 和 DTO 映射。
- [x] 更新设计、API、示例及验收，按已有授权 commit + push。

实现提交：`4a489d2`，已推送至 `origin/master`。

## Scope

首轮实现单层 has-many 和单列唯一父键。关系描述独立于模型构造器，KSP 使用同一个公共 API；
不要求模型增加框架关系属性。自动关系注解、belongs-to、嵌套 include/写入、多对多、JOIN、物理外键/索引
及其他后端留在后续里程碑。本轮不改变现有数据库表定义。

## Verification

2026-10-28，JDK 23：

```sh
env JAVA_HOME=/path/to/jdk-23 \
  ./gradlew clean build :examples:quickstart:run :examples:manual-table:run --console=plain
env JAVA_HOME=/path/to/jdk-23 \
  ./gradlew build :examples:quickstart:run :examples:manual-table:run --console=plain
```

clean build 通过；随后收齐公开批量结果接口和失效事务验证，最终 build 再次通过。
共 56 个测试，零失败、零跳过。KSP 的 5 个功能测试包含 32 个预期编译失败场景，
验证外部包直接使用生成字段 builder、关系类型、名称碰撞、保留字和增量生成。

- 新增 RelationIntegrationTest 9 个真实 SQLite/公共 Executor 契约测试，覆盖隐藏键、分页、分批、
  空结果、NULL、基数、映射失败、子查询取消、事务复用、结果 shape 和执行前拒绝。
- 新增 BatchContractTest 4 个存储计划测试，覆盖键去重、NULL 输入排除、无效计划/能力/预算、
  错误结果回滚、整个计划的并发 gate 和事务句柄失效。
- GeneratedModelTest 验证生成更新 builder 的不可变赋值、显式 NULL、空更新拒绝，
  以及已有事务内的 has-many 加载。两个可运行 consumer 均完成父子加载和清理。
- 人工审查确认模型与 mapper 留在 model，批量依赖/分组及连接所有权归 Runtime，
  Connector 继续只接收既有 QuerySql/Transaction；SQL 值经绑定，不引入模型反射或 Exposed 依赖。

兼容：原单表和通用赋值 API 保留，实验性 consumer 需重新构建；自定义 Executor 的新批量方法默认明确拒绝，
可选实现者可通过公开 BatchReadResponse 提供带 shape 校验的结果。已有数据库表定义不变。
