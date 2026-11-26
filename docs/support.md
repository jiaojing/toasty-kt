# 0.1 候选版支持范围

候选版本：0.1.0-rc.1。里程碑与后续安排见 [路线图](roadmap.md)，构建和交付见 [独立工程消费](consuming.md)。

## 验证矩阵

| 维度 | 本轮验证范围 |
| --- | --- |
| 应用运行时 | Java 17 与 Java 23；生产代码同时限制到 Java 17 API 和字节码 |
| 构建环境 | Gradle 8.14.4、JDK 23；应用运行时与 Gradle/KSP 构建环境分别选择 |
| Kotlin 与生成 | Kotlin 2.4.21、可选 KSP2 2.3.12、KotlinPoet 2.4.0；版本固定于 catalog |
| PostgreSQL | 真实嵌入式 PostgreSQL 18.6、pgJDBC 42.7.14、应用持有 HikariCP；共享契约和 DAO 案例 |
| SQLite | Xerial sqlite-jdbc 3.53.4.0；文件数据库、外部 DataSource、共享契约和 DAO 案例 |
| Maven 消费 | 七个库坐标；无 KSP 的 POM-only 工程与启用 KSP 的 Gradle metadata 工程 |
| 本地平台 | macOS arm64；其他操作系统/架构及其他数据库版本尚未纳入本次实跑矩阵 |

此矩阵是已验证的组合，不把依赖的最低版本或其他平台兼容性当作额外承诺。
KSP 只在构建期生成普通扩展；普通 DAO、Table 和 Mapping 无需处理器。

## 可依赖的边界

- **构造与执行**：Query/Command 不持有连接；只有 runOn/Database.run 执行。one/oneOrNull 声明基数，limit 显式控制 SQL 行数。
- **DSL**：单表条件、投影、CRUD、聚合、分组、去重与分页；复杂 JOIN、CTE、窗口查询写参数化 SQL，复用 Mapping 和事务。见 [Table API](table-api.md)、[SQL Mapping](mapping.md)。
- **约束与写入**：单列/组合主键和唯一约束，指定完整键的原子冲突写入，RETURNING 和同 SQL 批写；未支持的能力在执行前明确拒绝。见 [约束与冲突](table-api.md#表级约束)。
- **映射**：显式 decode、nullable、codec/transform；缺列、非法 NULL、重复输出标签等明确失败。原生 SQL 不做隐式字段推断或 DTO 反射构造。
- **连接**：应用创建和关闭 DataSource/连接池，库借还连接；接受独立 autoCommit=true 连接。已有外部事务连接明确拒绝。
- **事务**：显式传入 tx；成功提交，异常/取消回滚。不自动重试，不跨数据源协调事务。自动提交后发生映射异常无法撤销写入；需要原子映射时使用显式事务。
- **资源与大结果**：结果完整缓冲，返回前关闭 JDBC 资源；调用方分页。取消不能保证已经发出的写入未发生，queryTimeout 是 JDBC 语句选项。见 [JDBC](jdbc.md)、[批处理](sql-execution.md)。
- **存储差异**：通用 TEXT codec 与 PostgreSQL Native*Codec 显式区分，SQLite 拒绝 PG 原生 scalar；JSON 为 PG JSONB / SQLite 校验 TEXT。见 [Codec](codecs.md)、[JSON](json.md)。

## 接入前明确的范围

MySQL Connector 作为独立里程碑；MySQL 协议兼容的服务也需要单独验证 SQL/事务能力。
通用 DAO 用法见 [quickstart](../examples/quickstart/README.md)，后端行为由驱动测试与共享契约验证。

createSchema 是显式初始化与测试工具，业务 schema 迁移由应用管理。
Spring 事务适配、JSON serializer 便利模块、流式读取、自动迁移和复杂 JOIN DSL 不阻塞本候选版。
候选版完成独立接入准备；真实业务项目的试点与稳定 0.1.0 发布按路线图继续验收。

## 版本约定

日常开发默认 0.1.0-SNAPSHOT；候选制品使用显式指定的 0.1.0-rc.1。
交付出去的候选/稳定坐标不覆盖；修正后使用新版本，记录 API、SQL 行为和迁移差异。
0.x 不隐含 JVM 二进制兼容承诺；升级时重新编译应用，必要的破坏性变化提供迁移说明。
core AST / Operation / Connector 的实现方同样需要关注变更说明。
