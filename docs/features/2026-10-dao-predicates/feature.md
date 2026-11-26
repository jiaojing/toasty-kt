# DAO 查询条件与 JDBC 超时

## Feature

普通 DAO 需要按范围、NULL 和多个备选条件查询及更新记录，当前 eq/and/inList 不够表达这些常用单表操作。
同时为 JDBC Connector 提供显式 queryTimeout 配置，保持 Query 独立、执行入口仍为 runOn(database)。

## Design

- Path 增加 neq、gt/gte/lt/lte、between、isNull/isNotNull 和 notInList；Predicate 增加 or 和 !。
  String/nullable String 列提供 like(pattern, escape)，默认反斜线转义，模式与转义符都作为参数绑定。
- between 是包含端点的两个比较；notInList 复用 NOT IN 谓词，不把 SQL NULL 改为 Kotlin 集合语义。
  neq(null) 等价 IS NOT NULL；普通比较排除 NULL 右值。排序按数据库的存储类型与 collation，
  TEXT codec 不因此获得数字或时间运算语义。LIKE 大小写规则继续由后端决定。
- core 验证布尔组合、比较类型和 LIKE 文本类型，runtime 统计每个新表达式的绑定预算；
  JDBC 序列化始终带括号并参数化，错误在连接前拒绝。
- 两个 JDBC Connector 接收可选 kotlin.time.Duration queryTimeout。null 保留驱动默认；
  ZERO 设置 JDBC 0；正数向上取整为秒，拒绝负数、无穷和超范围。
  配置用于普通语句、批处理和 createSchema，不限制连接获取、事务 commit/rollback 或整个 DAO 方法。
- 使用 JDBC setQueryTimeout 的真实驱动行为：PG 可取消执行，SQLite 3.53.4.0 主要调整 busy timeout，
  不承诺中断 CPU 查询；SQLite 秒转毫秒需要额外范围限制。批次范围与读取阶段遵循驱动实现。
  SQLTimeoutException 与 PG 57014 映射为 StatementCancelled，保留 cause，区别于协程取消。
  PG 取消后事务仍须回滚，无自动重试。

## Acceptance

- [x] 两后端同一套查询/更新断言验证比较、组合、NULL、IN、LIKE 及参数化预览。
- [x] 非法条件与超绑定预算在获取连接前拒绝，包含关系子查询的预算计算。
- [x] JDBC 超时配置保留默认、按秒取整且范围明确；普通 SQL、批处理和 DDL 均应用设置。
- [x] 真实 PG 慢语句被取消，事务回滚且单连接池可复用；SQLite 锁等待设置与恢复按实际驱动验证。
- [x] 文档/DAO 示例与迁移说明更新，完整构建和 quickstart 通过。

## Tasks

- [x] 实现条件、类型验证、参数预算与两个后端共用契约。
- [x] 接入 queryTimeout 并验证驱动执行、错误与连接复用。
- [x] 同步文档与 DAO 示例、回归和审查。
- [x] 按已有授权提交推送并记录交付。

## Verification

- JDK 23 下 `./gradlew build :examples:quickstart:run --console=plain` 通过。
  本轮新增 11 项测试：两后端共用条件断言各 2 项、绑定预算 1 项、JDBC 配置/错误 3 项、PG 1 项、SQLite 2 项。
- 最后补强 SQLite 锁等待的耗时断言后，定向运行 `:toasty-driver-sqlite:test --tests toasty.sqlite.SqliteTimeoutTest` 通过：
  1 秒 queryTimeout 优先于应用的 5 秒 busy timeout，随后恢复 busy timeout 且连接可继续写入。
- PG 真实 pg_sleep 查询与部分已执行的写批次被取消，捕获取消后仍阻止提交；回滚后单连接池可复用。
- 两后端共用查询与写入断言验证范围端点、布尔分组、SQL NULL、空列表、LIKE 转义及注入样式字符串的参数绑定。
- 审查确认 Query/Operation 没有混入执行配置，参数预算包含 LIKE 的 escape 参数；
  新 Expr/错误 case 与 consumer 重编译、PG 取消捕获行为已写入迁移说明。

## References

- [JDBC Statement 超时](https://docs.oracle.com/en/java/javase/23/docs/api/java.sql/java/sql/Statement.html#setQueryTimeout(int))
- [pgJDBC 超时选项](https://jdbc.postgresql.org/documentation/use/#connection-parameters)
- [SQLite JDBC 3.53.4.0 实现](https://github.com/xerial/sqlite-jdbc/blob/3.53.4.0/src/main/java/org/sqlite/jdbc3/JDBC3Statement.java)

## Delivery

- 实现提交：`2edef93`，已推送至 origin/master。
