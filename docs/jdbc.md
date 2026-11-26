# DataSource 与 SQL 后端

应用继续依赖 toasty.Database。JDBC Connector 依赖 javax.sql.DataSource，数据源和连接池由应用创建、配置和关闭。

```kotlin
import toasty.Database
import toasty.model.schemaOf
import toasty.postgres.PostgresConnector

val connector = PostgresConnector(dataSource)
val database = Database(schemaOf(Users, Todos), connector)
val users = UserDao(database)
```

PostgreSQL 模块的生产依赖不包含 pgJDBC 或具体连接池；应用提供已经配置好的 DataSource 和驱动。
JSON 绑定使用 pgJDBC PGobject，适配器仅在编译时依赖 pgJDBC，运行时由应用提供。
SQLite 同时支持 SqliteConnector(dataSource) 和已有 SqliteConnector(path)。Path 入口创建文件数据源并启用外键；
外部 DataSource 的 URL、凭证、外键/时区/连接初始化等配置由应用负责，Connector 不改写这些配置。

## 连接与事务所有权

- 每次独立执行借一条连接，用完调用 Connection.close；池实现将其归还。
- DataSource 必须提供独立的 autoCommit=true 连接。拒绝已有事务连接，归还句柄并报 InvalidTransaction，
  不回滚、提交或自动参与 Spring/外部事务。
- database.transaction 回调仍接收 Database 句柄；复用同一条连接，正常提交，异常/取消回滚。
- 库只改变 autoCommit，在事务结束/归还前恢复为 true；DataSource 配置的 isolation/readOnly 等保持。
- 回滚或状态恢复失败时尝试 Connection.abort，再关闭句柄；不切换未知事务到 auto-commit，避免意外提交。
  原始错误保留，abort/close 的失败附为 suppressed，库不关闭应用 DataSource。

PostgreSQL 执行 SQLException 后，已有事务必须回滚。即使业务捕获异常，后续执行和 commit 仍拒绝，
避免服务器已回滚却被报告为成功。SQLite 继续保留自身语句错误恢复规则；批处理在两后端均遵守 rollback-only 契约。

## PostgreSQL 原生类型

当前 UUIDCodec/BigDecimalCodec/InstantCodec 等仍是明确的 TEXT 表示，跨后端保持原约定。
需要 PostgreSQL 原生列时显式选择：

| Codec | PostgreSQL 类型 | 语义 |
| --- | --- | --- |
| NativeUUIDCodec | uuid | 原生 UUID 绑定/读取 |
| NativeBigDecimalCodec | numeric | 数据库十进制数值语义 |
| NativeInstantCodec | timestamp with time zone | 时间点，经 UTC OffsetDateTime 适配 JDBC |
| NativeLocalDateCodec | date | 本地日期 |
| NativeLocalDateTimeCodec | timestamp without time zone | 本地日期时间，不添加时区 |
| NativeTimestampCodec | timestamp with time zone | java.sql.Timestamp 经 Instant 保存 |

这些 codec 支持 nullable/transform，也共用于 Table、SQL 参数和 Mapping。SQLite 明确拒绝这些原生 scalar，
需要 SQLite 表示时选择已有 TEXT codec。切换 codec 是显式 schema/数据迁移，不会自动替换已有 TEXT 列。

```kotlin
object Payments : Table<Payment>("payments") {
    val id = column("id", NativeUUIDCodec, key = true)
    val amount = column("amount", NativeBigDecimalCodec)
    val paidAt = column("paid_at", NativeInstantCodec.nullable())
    // override decode(row) ...
}
```

PostgreSQL 时间遵循微秒精度，不承诺纳秒原样返回；native numeric 不承诺 Java BigDecimal 的负 scale/指数表示不变。
原来的 TEXT codec 继续适合需要精确文本往返的场景。JDBC 必须先知道 PG 参数类型才能描述某些查询，
例如 ? IS NULL；适配层先绑定类型再获取元数据，原生 NULL 带明确 PostgreSQL 类型，不靠字符串猜测。

依据：[pgJDBC 时间映射](https://jdbc.postgresql.org/documentation/query/#using-java-8-date-and-time-classes)、
[PostgreSQL 时间精度](https://www.postgresql.org/docs/current/datatype-datetime.html)。

## SQL 边界与共有实现

SQL 保持后端原生语法，通过 JDBC 占位符绑定。PostgreSQL 词法边界识别 dollar quote、嵌套注释、E-string 和普通引号，
拒绝脚本/事务控制；SQL 语义由数据库验证。批处理首期仍限同 SQL 普通 DML，不支持 WITH/RETURNING。

toasty-driver-jdbc 共用连接/事务、资源清理、语句执行、SQL 序列化、结果映射和批计数。
两个具体后端持有 SQL/DDL、类型、参数绑定差异和错误分类。Database/DAO/Query API 不随驱动变化。
createSchema 仍是显式初始化/测试工具，不提供自动迁移。

结构化冲突写入使用 Statement.Insert.conflict，仍派发 Operation.QuerySql。
Capabilities 的 targetedConflictIgnore / targetedConflictUpdate 分别声明指定键忽略和更新，默认 false。
Planner 在取得连接前验证目标约束、incoming 作用域、返回能力和绑定预算；两个 JDBC 方言启用原生 ON CONFLICT。
更新旧值通过 INSERT 目标别名引用，incoming 通过 excluded 引用，不受真实表名是否为 excluded 影响。
多列目标要求完整匹配 TableDef 的主键或唯一键集合，生成 ON CONFLICT (a, b)，不增加绑定参数。
createSchema 生成表级组合 PRIMARY KEY/UNIQUE；单列仍在列定义内渲染，保留 SQLite 自增要求。
所有主键列显式 NOT NULL，组合主键不提供 auto；外部后端应读取表级键元数据。
后端不能以捕获异常或先读后写模拟同一契约；当前无 MySQL 适配。
写法与结果语义见 [插入冲突](table-api.md#插入冲突)。

JSON 的 PostgreSQL 原生类型、SQLite TEXT 校验及应用 serializer 接线见 [JSON](json.md)。

## JDBC 语句超时

```kotlin
import kotlin.time.Duration.Companion.seconds

val connector = PostgresConnector(dataSource, queryTimeout = 3.seconds)
// SqliteConnector(dataSource, queryTimeout = 3.seconds) 和 Path 构造器也支持。
```

queryTimeout 是 Connector 的执行配置，不进入 Query/Command，也不修改数据源的连接池配置。
null 不调用 setter，保留驱动默认；ZERO 显式传 JDBC 0；正数向上取整为整秒。
构造时拒绝负数、无穷和超过 Int.MAX_VALUE 秒的值；SQLite 额外限制为 2,147,483 秒，
防止驱动转毫秒溢出。普通查询/写入、批处理、include 的各条语句及 createSchema 均设置该值。

这是 Statement.setQueryTimeout 的驱动语义，不是整个方法或事务的截止时间。
连接获取、prepare/元数据、结果读取是否覆盖，以及批次按每行还是整体计时，取决于 JDBC 驱动；
commit/rollback、应用映射和连接池等待不受此选项限制。连接/网络超时仍在 DataSource/驱动上配置。
协程取消不等价于终止正在运行的阻塞 JDBC 调用。

| 后端 | 当前驱动行为 |
| --- | --- |
| PostgreSQL / pgJDBC 42.7.14 | 使用驱动定时取消执行；取消信号和网络故障仍受驱动连接配置约束 |
| SQLite / Xerial 3.53.4.0 | 执行期间临时调整 busy timeout，完成后恢复；限制锁等待，不是 CPU 查询的墙钟超时。JDBC 0 仍保留已有 busy timeout |

SQLTimeoutException 和 PG SQLState 57014 变成 StatementCancelled，并保留原始 cause；57014 也可能由服务端或其他调用方取消触发，
不据此断言一定是本地超时。它与协程 CancellationException 分开。SQLite 锁等待结束仍按 SQLITE_BUSY 报 BackendFailure。
PG 事务捕获取消异常后仍必须回滚，批处理失败继续遵守 rollback-only；库不会自动重试写入。
自动提交写入的取消/连接失败不保证数据未落库。

依据：[JDBC 超时契约](https://docs.oracle.com/en/java/javase/23/docs/api/java.sql/java/sql/Statement.html#setQueryTimeout(int))、
[pgJDBC 选项](https://jdbc.postgresql.org/documentation/use/#connection-parameters)、
[SQLite 固定版本实现](https://github.com/xerial/sqlite-jdbc/blob/3.53.4.0/src/main/java/org/sqlite/jdbc3/JDBC3Statement.java#L420)。

## 后端契约验证

SqlDriverContract 位于 toasty-model/src/testFixtures，两个驱动通过 testImplementation(testFixtures(...)) 使用。
Gradle 将其导出为独立测试 variant，正常的 toasty-model JAR 不包含测试类或 JUnit。
同一套断言验证 DAO/映射、SQL、预览、批处理、事务、取消与连接复用。

PG 测试额外使用独立的真实嵌入式 PostgreSQL 18.6 与 HikariCP；通常使用单连接池验证归还，
竞争写入契约单独使用双连接池，并在两条事务均取得连接后同时释放写入。驱动和池依赖仅进入测试 classpath。
运行 ./gradlew build 会自动准备测试数据库，无需连接已有业务数据库或安装 Docker。
