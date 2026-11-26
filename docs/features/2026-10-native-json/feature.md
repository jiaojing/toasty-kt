# JSON 存储与独立消费验证

## Feature

让应用的 map/list 经同一 codec 与映射链路读写 PostgreSQL 原生 JSON，
保留普通 TEXT JSON 的显式选择，并验证仓库外工程通过 Maven 产物使用这些公共 API。

## Design

- core 增加 ScalarType.JSON / Value.Json，携带 JSON 文本，不依赖解析器，不声称文本已经通过语法校验。
  JsonCodec 是 JSON 文本与该存储类型的低层转换；应用通过 transform 接入自己的 serializer。
- PostgreSQL 默认 DDL 为 jsonb，读取已有 json/jsonb，使用 pgJDBC PGobject 绑定有类型的值、带 jsonb 类型的 NULL。
  pgJDBC 为适配层 compileOnly，运行版本仍由应用的数据源提供；公共 API 不暴露驱动类。
- SQLite JSON 明确采用 TEXT + json_valid CHECK，参数/结果承载 JSON 文本；SQLite 没有独立 JSON 存储类，
  任意 SQL 输出是否为合法 JSON 由 SQL/应用 serializer 负责，读取不解析/猜测普通 TEXT。
- Value.Null 是 SQL NULL，Value.Json("null") 是 JSON null。JsonCodec.nullable() 保留两者差别。
  领域 serializer 自己将 JSON null 解成 Kotlin null 时可能合并信息，应用可使用 JsonElement 等类型保留差别。
- JSON 文本的格式、key 顺序、重复 key 和数字表示不承诺往返不变；jsonb 以数据库语义为准。
  通用 DSL 首期仅提供 JSON 列的 NULL 判断，JSON 比较/包含/提取使用参数化原生 SQL。
- 应用 JSON codec 使用 JsonCodec.transform，普通 StringCodec.transform 的 TEXT 路径另有兼容断言。
  用合法但领域类型错误的 JSON 验证部分投影与解码失败；非法 JSON 由数据库拒绝并验证事务回滚。
- 为库产物配置临时本地 Maven 发布，独立消费工程只使用坐标，不通过 project/includeBuild 或直接 JAR 引用。
  分别验证无 KSP 与启用 KSP，不发布到外部仓库。

## Acceptance

- [x] JSON 的值/类型、DDL、绑定、标量/Mapping/Table/RETURNING/批处理均走现有链路。
- [x] SQL NULL、JSON null、JSON 字符串 "null" 明确区分；带类型的 ? IS NULL 无类型推断错误。
- [x] PG 原生 json/jsonb 严格读取，TEXT 与 JSON 不自动互相转换；SQLite JSON 列拒绝非法 JSON，普通 TEXT codec 仍可用。
- [x] 两后端验证实际存储类型、部分投影、领域解码失败后的连接复用和非法写入事务回滚。
- [x] JSON 比较等不支持的 DSL 在连接前拒绝，原生 SQL JSON 操作保持参数化。
- [x] 临时 Maven 仓库产物可由两个独立工程构建运行，KSP 为可选项，运行时依赖无 JUnit/JSON 解析器或强制连接池。
- [x] 全量构建与 quickstart 通过，更新使用、类型、迁移和交付文档。

## Tasks

- [x] 接入 JSON 存储类型、codec 与两个 JDBC 方言。
- [x] 加入低层存储与应用 codec 回归。
- [x] 打通本地 Maven 产物与独立消费验证。
- [x] 文档、审查、提交推送。

## Verification

以下为该阶段的历史记录，测试总数包含后来移除的应用案例；当前验收命令见 [消费文档](../../consuming.md)。

- JDK 23 下 `./gradlew build :examples:quickstart:run --console=plain` 通过。
- 最后补强 JSON Mapping/非 nullable NULL 与独立消费者的 POM-only/无驱动预览后，
  `./gradlew :toasty-driver-postgres:test :toasty-driver-sqlite:test :tests:consumer:test --console=plain` 通过。
- 当时 134 项测试，0 failure/error/skipped。
- 两个独立消费者实际从 verification Maven 坐标解析并运行，验证 JAR/传递依赖、POM 与 Gradle metadata、
  SQLite JSON CRUD/事务/SQL、KSP 生成，以及没有 pgJDBC 时的 PostgreSQL 纯预览。
- 消费端 runtimeClasspath 验证无 JUnit/test-fixtures/JSON 库/连接池/pgJDBC/处理器工具库；
  发布的正常 model/PG POM 与 metadata 也没有这些运行依赖。
- 审查 JSON 文本信任边界、SQL NULL/JSON null、格式规范化、DDL 约束、codec/schema 迁移和驱动资源所有权；
  没有引入 JSON 查询 DSL、解析器依赖或外部发布。文档本地链接与 `git diff --check` 通过。

## References

- [PostgreSQL JSON](https://www.postgresql.org/docs/18/datatype-json.html)
- [SQLite JSON](https://www.sqlite.org/json1.html)
- [pgJDBC PGobject](https://jdbc.postgresql.org/documentation/publicapi/org/postgresql/util/PGobject.html)

## Delivery

- 实现提交：`7b15979`，已推送至 origin/master。
