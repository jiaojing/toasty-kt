# 手写 Table 与结果映射

## Feature

用户可以不应用 KSP、不声明注解模型，直接定义类型化 Table，并将结果映射为领域对象。
手写定义、KSP 生成模型共用列构造、查询、行解码、基数和执行语义，继续复用 Operation/Connector。
基线为已推送的 `b50af4e`（交付记录 `0f6dbe8`）。

## Acceptance

- [x] 无 KSP 的独立 consumer 可以声明 Table 并完成真实 SQLite CRUD 和事务。
- [x] Table 不要求主键或 data class；字段类型、模型根和行读取归属保持编译检查。
- [x] schema 注册/首次查询后冻结列定义，后续修改明确拒绝，重复列和非法主键在 I/O 前失败。
- [x] 通用 insert 缺少必填值在执行前失败；显式 NULL 与缺少赋值仍有区别。
- [x] 手写查询可 map<Domain>，mapper 不使用模型反射，不从 lambda 猜测 SQL 投影。
- [x] 可复用 RowMapper 声明输入列，SQL 仅选择声明列；未选择的列读取明确失败。
- [x] NULL 与无行分开；单行基数在调用领域 mapper 前检查；mapper 异常正确传播。
- [x] 可用 ValueCodec 转换领域值类型，含 nullable 和数据库生成键，无静默类型转换。
- [x] insert returning、读取投影和生成模型共用结果查询与 mapper，事务映射失败仍回滚。
- [x] KSP 使用公共列定义 API，原有生成入口与类型安全编译测试继续通过。
- [x] 手写 Table 的错误字段类型、跨根谓词/赋值/Row 访问在真实 Kotlin 编译中失败。
- [x] clean build、原有测试、生成模型与无 KSP 示例全部通过。

## Tasks

- [x] 收敛公共列定义、结果映射和 API 兼容方案。
- [x] 实现 Table、共享 Query/ResultQuery、RowMapper、领域 codec 与 KSP 复用。
- [x] 通过真实 SQLite、无 KSP 编译、映射错误和现有回归验证。
- [x] 更新文档与 consumer，并按已有授权提交、推送。

实现提交：`d314d22`，已推送至 `origin/master`。

## Verification

2026-10-27，JDK 23：

```sh
env JAVA_HOME=/path/to/jdk-23 \
  ./gradlew clean build :examples:quickstart:run :examples:manual-table:run --console=plain
```

构建通过，两个示例完成真实 SQLite CRUD 和事务。共 43 个测试，零失败、零跳过；
其中 TestKit 的 5 个测试包含 23 个预期编译失败场景。clean build 复用了未变化任务的 Gradle 缓存，
本轮修改的编译契约测试重新运行。

- TableIntegrationTest 新增 14 个测试：无主键表、领域 codec、投影裁剪、NULL 与基数、
  RETURNING 单次执行、映射失败/取消、事务回滚、冻结和执行前校验。
- ProcessorFunctionalTest 保留生成模型和增量验证，新增无 KSP consumer 与 8 个类型安全反例。
- GeneratedModelTest 混合注册生成模型和手写表，验证同一事务中的原子回滚。
- 原有内核、连接生命周期、SQLite 和模型映射测试全部保留。

人工检查确认两类入口共用 Query/ResultQuery/RowMapper 和列定义 builder，
Operation、Connector、存储 AST 与数据库 schema 未变，无 Exposed 依赖或模型反射。
兼容性限制：ModelQuery/ProjectedQuery/ModelRow 收敛为源码别名，已有 consumer 需要重新构建。
自动提交写入的映射失败不会撤销数据，显式事务中的映射失败会回滚；文档及真实 SQLite 测试覆盖两种行为。
