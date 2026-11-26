# SQL 基础能力设计

## 类型

core 增加 DOUBLE/BYTES 存储值；Int 映射 INTEGER 并检查范围。ByteArray 入值/出值复制、按内容相等。
UUID/BigDecimal/Instant/LocalDate/LocalDateTime/Timestamp 使用明确的 TEXT codec，保持十进制精度、scale 和时间纳秒。
时间不隐式依赖系统时区。BigDecimal TEXT 不承诺数据库数值排序/运算，Instant 文本也不承诺跨格式的字典序。
Double 仅接收有限数；NULL、存储类型和领域解析继续严格验证。

## 预览与观测

Connector 提供可选的纯 preview(schema, operation)，SQLite 与实际执行共用序列化。
SqlPreview 保留 SQL、参数组和结果列；一个普通语句有一组参数，批量语句有多组。
toString 只展示类型和参数组数量，调用方可显式读取值，不内插为可执行 SQL。
Database.preview 复用命令描述和 Planner 检查，不持有 PreparedStatement，不连接数据库，不校验数据库实际 schema。
one/oneOrNull 预览相同的最多两行 SELECT；原生 SQL 不改写；动态 include 的完整 SQL 依赖读取父键，明确拒绝静态预览。

observed 包装 Connector/Connection，SQL 事件在驱动操作结束后记录 Duration 和失败；事务控制本身不作为 SQL 事件。
不额外连接、不记录领域对象/结果行；SQL 事件是语句级而非事务提交确认。
普通 observer Exception 隔离；CancellationException 传播，数据库原始失败优先且回调失败附为 suppressed。

## 批处理

WriteBatch 承载普通结构化/原生写入 Operation 的快照，拒绝结构化读取、RETURNING 和事务操作。
batch(items) 只构造命令，不执行；每个 Command<Long> 必须可声明为普通写入，不能把标量查询 one() 混入。
Planner 验证每行及其绑定预算，驱动纯预览验证 SQL 与参数形状一致；SQLite 首期原生 batch 仅允许
INSERT/UPDATE/DELETE/REPLACE 且无 RETURNING，不提供 WITH 批写入、混合 SQL 或返回实体/主键。
空批次运行无 I/O；空批次无 SQL 可预览。

Operation.BatchWrite 与 batchWrites 能力显式接入；不支持的后端不退化成循环单条执行。
Db 通过已有 transaction 生命周期执行独立批次；事务内复用传入句柄。SQLite Connection 要求批次处于事务内。
驱动只 prepare 一次，先验证参数槽，再 addBatch，最后 executeLargeBatch。
BatchResult 按输入顺序保留 Known(count)/Unknown，不将 JDBC SUCCESS_NO_INFO 冒充零。
执行失败或取消后事务 rollback-only，即使业务捕获失败也拒绝 commit；回滚/清理继续复用现有路径，无重试。

JDBC 计数依据：[Statement](https://docs.oracle.com/en/java/javase/23/docs/api/java.sql/java/sql/Statement.html#executeLargeBatch())。
新增存储 scalar 和 Operation case 要求外部穷尽分支及自定义后端重编译；旧 scalar 的已有表表示不变。
