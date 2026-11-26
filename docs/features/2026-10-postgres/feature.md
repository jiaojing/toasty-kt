# DataSource 与 PostgreSQL 接入

## Feature

DAO 继续只依赖 toasty.Database。JDBC Connector 接收应用持有的 DataSource，应用创建并关闭池，
库只借还连接。新增 PostgreSQL 后端，用真实数据库和连接池验证现有 DSL、SQL/Mapping、预览、批处理和事务。

## Design

- 第二后端落地时提取实际共有的 JDBC 执行/资源清理与 SQL 序列化，放入 toasty-driver-jdbc。
  SQLite/PG 各自提供类型绑定解码、DDL、SQL 词法边界和错误分类。
- SqliteConnector(Path) 保留，并增加 DataSource 构造器；PostgresConnector(DataSource) 不拥有数据源。
- DataSource 必须提供独立、autoCommit=true 的连接，不自动加入 Spring/外部已有事务。
  事务结束和关闭前恢复库改变的 autoCommit；回滚/恢复失败时尝试 abort，避免脏连接重新使用。
- 当前 TEXT UUID/十进制/时间 codec 保持。新增 Native*Codec 与明确的 UUID/DECIMAL/INSTANT/DATE/DATETIME 存储类型，
  首期由 PG 支持，SQLite 明确拒绝，避免猜测字符串含义或静默改变已有字段表示。
- PostgreSQL 时间遵循数据库微秒精度；原生 numeric 遵循数据库数值语义，不承诺 Java BigDecimal 的负 scale 原样保留。
- PostgreSQL 词法边界覆盖 dollar quote、嵌套注释和 E-string；仍只接受单条查询/DML，不提供事务控制入口。
- 驱动、HikariCP、嵌入式 PostgreSQL 仅用于 PG 测试；生产 Connector 通过标准 JDBC/DataSource 工作。

## Acceptance

- [x] SQLite 原有用法和全部契约保持，DataSource 构造器不关闭应用数据源。
- [x] 两后端通过相同的普通 DAO/默认 Mapping、原生 SQL、预览、批处理与事务契约。
- [x] 真正 PostgreSQL 原生 UUID/numeric/日期时间的绑定与解码通过，包括 nullable 和严格类型错误。
- [x] 实际连接池的借还、异常、取消、rollback-only 和连接复用状态验证通过；清理失败有可执行验证。
- [x] pg SQL 注释/引号/参数和多语句边界明确，失败不丢失原始原因。
- [x] 完整构建和 quickstart 通过，更新连接池和类型使用文档，审查后按已有授权提交推送。

## Tasks

- [x] 实现 JDBC 共性与 DataSource 生命周期，迁移 SQLite 并回归。
- [x] 实现 PostgreSQL 方言和原生类型 codec，保持 TEXT codec 兼容。
- [x] 加入两个后端共用契约和真实 PostgreSQL/池验证。
- [x] 同步文档、构建与审查，提交推送。

## Verification

- JDK 23 下运行 `./gradlew build :examples:quickstart:run --console=plain`：通过。
  共 95 项测试，0 failure/error/skipped；PostgreSQL 使用真实嵌入式 18.6 和 HikariCP 单连接池。
- 两驱动各运行同一组 6 项 SqlDriverContract 测试，覆盖普通 DAO、原生 SQL、预览、批处理、事务与协程取消。
- PG 专属验证覆盖原生类型/NULL、微秒精度、带类型的 `? IS NULL`、批写入重写、词法边界及捕获语句异常后仍须回滚。
- JDBC 故障验证覆盖借连接时取消、已有外部事务拒绝、归还前状态恢复，以及回滚失败后的 abort/close 和错误保留。
- 核对正常 toasty-model JAR 无 testing/JUnit 类，共享断言只在独立 test-fixtures JAR 中。
- 核对 PostgreSQL 的 runtimeClasspath：无 pgJDBC、HikariCP、Zonky，应用自行提供驱动与池。
- 审查连接/数据源所有权、事务失败状态、类型表示与测试依赖边界。外部 DataSource 初始化归应用负责，
  SQLite Path 便捷入口继续启用外键；旧 TEXT codec 不变，新增原生 scalar 的重编译/迁移边界已写入文档。

## Delivery

- 实现提交：`af788fc`，已推送至 origin/master。
