# 执行内核

## Feature

让独立 Kotlin consumer 通过 Statement → Planner → Operation → Connection 完成真实数据库操作，
验证后续模型 API 和 KSP 可以依赖的执行协议。设计依据：[design.md](../../design.md)。

### Scope

首期实现 Gradle 工程、存储 schema/AST、能力检查、Operation/结果协议、SQLite JDBC、
显式 Db/Transaction 生命周期和可运行 quickstart。不引入 Exposed，不实现完整 ORM 或代码生成。

## Acceptance

- [x] 使用固定 Gradle wrapper 完成 clean build/test，quickstart 可运行。
- [x] 通过 Statement 完成插入、条件查询、排序/limit、更新与删除，返回行或影响数量。
- [x] 引号和 SQL 片段作为值不会改变 SQL 结构；绑定与 NULL/Boolean/Long/String 正确往返。
- [x] 错误字段归属、类型、缺少必填列或 unsupported RETURNING 在连接 I/O 前被拒绝。
- [x] 显式 assignment 区分不修改字段与写入 NULL。
- [x] 成功事务提交，异常和取消事务回滚；连接关闭，作用域外 tx 不可再执行。
- [x] 事务内误用同一 Db 和嵌套事务明确失败，不静默开启另一条自动提交连接。
- [x] 连接关闭后执行被拒绝，close 幂等，数据库约束冲突有稳定错误分类。
- [x] 核心/Runtime 不依赖 JDBC、sqlite-jdbc 或 Exposed。

## Tasks

- [x] 建立设计、执行协议和工程。
- [x] 实现单步 Planner 与 SQLite 执行器。
- [x] 实现 Runtime 会话与事务作用域。
- [x] 通过集成验证与 quickstart，回写验收结果。

## Verification

2026-10-27，JDK 23、Kotlin 2.4.21、Gradle 8.14.4，全部编译启用 warnings-as-errors。

```sh
./gradlew clean build :examples:quickstart:run
./gradlew :toasty-core:dependencies --configuration runtimeClasspath
./gradlew :toasty-runtime:dependencies --configuration runtimeClasspath
git diff --check
```

- `SchemaContractTest`：2 个用例，schema 合法性与结果边界。
- `ExecutionContractTest`：7 个用例，规划前置校验、能力拒绝、Operation 分发、会话关闭、
  单会话事务、清理失败与并发拒绝。
- `SqliteIntegrationTest`：9 个用例，真实数据库 CRUD、绑定、NULL、RETURNING、排序/limit、
  数值边界、提交/异常/取消回滚、约束冲突、关闭状态和标识符引用。
- 合计 18 个测试通过，无失败或跳过；quickstart 完成插入、事务更新、查询与删除。
- core 运行时依赖仅标准库及其 annotations；Runtime 额外依赖 core 和协程，无 JDBC/SQLite/Exposed。
- 命名空间与源码目录统一为 `toasty`，未保留旧反向域名前缀。

## Notes

2026-10-27 用户已授权 commit + push，并继续按 design.md 推进后续里程碑。
提交前已复核执行边界、事务取消与资源归属，未发现阻断项；版本和验证范围见上文。

已提交并推送：`e619a5f`，`origin/master`。
