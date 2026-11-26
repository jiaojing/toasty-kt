# 显式插入冲突处理

## Feature

在现有 insert → returning → runOn 链路中增加指定冲突键后的忽略与更新。
用于 DAO 的 getOrAdd 和按唯一键写入；由数据库完成一次原子写入，不自动查询、重试或吞掉其他约束错误。

## Design

- API：insert.onConflict(column).doNothing() / doUpdate { it[column] = incoming(column) }。
  onConflict 产生尚未完成的描述；两个动作返回 TableMutation，复用计数、投影和显式执行。
- 第一批仅支持已声明的单列主键或唯一列；目标和所有表达式必须属于同一 Table。
  doUpdate 必须显式提供赋值，未指定字段保持原值，不推导全字段覆盖。
  冲突插入至少显式提供一个插入字段；SQLite 不支持 DEFAULT VALUES 后追加 UPSERT，连接前明确拒绝。
- incoming(column) 是更新块提供的类型化表达式，表示本次 INSERT 提议的值。
  普通列引用表示已存储值；incoming 出现在其他语句位置时，在 I/O 前拒绝。
  可空列遵循 SQL NULL 规则，包括未提供的可空插入字段；自动生成列使用数据库生成值。
- core 扩充 Statement.Insert.conflict 与 Expr.Incoming，继续使用 Operation.QuerySql。
  Planner 校验约束、表达式作用域和绑定预算；Capabilities 分别声明指定键忽略与更新。
  不支持该契约的 Connector 在取得连接前拒绝，不使用先读后写模拟。
- PostgreSQL、SQLite 使用 ON CONFLICT(target) DO NOTHING / DO UPDATE SET。
  更新分支中的旧值引用使用 INSERT 目标别名，避免与 excluded 或同名表混淆。
  参数与 SQL 同时生成，更新常量计入批写形状和绑定预算；incoming 本身不增加绑定。
- 默认返回影响行数：插入/更新 1，忽略 0。RETURNING 只返回实际插入或更新的行；
  忽略时 oneOrNull 为 null，one 抛 RecordNotFound。映射不隐式读取已有记录。
- 参考 Ktorm 的显式冲突赋值、PostgreSQL/SQLite 的原生语义和 Rust Toasty 的 incoming 命名。
  联合唯一约束、条件更新、MySQL 的任意唯一键冲突语义、Spring 事务适配不在本次范围。

## Acceptance

- [x] PostgreSQL/SQLite 共享契约覆盖插入、忽略、显式更新、旧值与 incoming、NULL、计数和 RETURNING。
- [x] 非目标唯一约束仍报错；无效冲突目标、空更新、跨表、错误类型、incoming 逃逸均拒绝。
- [x] 能力与参数预算在连接前验证；批写计数、事务提交/回滚与真实竞争写入通过。
- [x] 普通 DAO 示例展示 getOrAdd 与 upsert，保留纯命令与 runOn 边界。
- [x] 全量构建、quickstart、独立 consumer 与 KSP 契约通过，更新文档并提交推送。

## Verification

- JDK 23 下 `./gradlew build :examples:quickstart:run --console=plain` 通过；174 项测试，0 failure/error/skipped。
- 新增 6 项共享数据库契约，在 PostgreSQL/SQLite 共运行 12 项：计数和结果、显式更新/映射、
  nullable 唯一键与 incoming、非目标约束错误、批写与事务、双连接竞争。
- 竞争测试在两条事务均取得连接后同时开始，忽略得到 0/1，两个递增均生效。
  各写入者的非目标唯一值独立，避免把同时违反多个唯一约束误当作只处理目标键的保证；
  最初并发测试确实触发 PostgreSQL 的另一个唯一键错误，错误保留契约由单独测试验证。
- runtime 两项新契约验证非法 AST、表达式作用域、冲突能力、RETURNING 能力及更新参数预算在连接前失败。
  模型层验证领域 value class codec、同结果类型的跨表布局，以及 incoming 表达式逃逸。
- KSP 的真实 consumer 编译验证新 API 和四类非法组合；两个独立 Maven 工程在有/无 KSP 下运行 JSON 冲突更新，
  并通过无连接的 PostgreSQL preview 检查，运行时依赖隔离继续通过。
- quickstart UserDao 的 getOrAdd 返回原记录，upsert 显式替换 name/enabled 并保持 id。

## Review

- 复用 Statement.Insert、Operation.QuerySql、TableMutation 和既有结果/事务路径，没有新建执行器、
  重试流程、隐藏 SELECT、全字段覆盖或 KSP 专用写入 API。
- 冲突目标在 storage schema 验证；incoming 只能出现在该 INSERT 的更新赋值树中，
  类型检查、聚合禁止、跨表检查和表达式绑定预算覆盖深层表达式。
- 两数据库共用原生 ON CONFLICT；真实表名 excluded 与 SQL incoming 命名空间通过目标别名隔离。
  SQL 参数顺序和 typed NULL 与序列化一致，批写仍验证相同 SQL/参数类型并原子回滚。
- 明确只提供单列主键/唯一约束；不改变已建表、存储 codec、DAO 的依赖或连接池所有权。
  新 Expr case 和能力字段的外部适配/重编译要求已写入模型 API 文档。
- 无关变更、调试残留和生产测试依赖检查通过；提交前检查包含新增文件。

## Delivery

- 实现提交：`0072a90`，已推送至 origin/master。
- 174 项测试、quickstart、KSP 与有/无 KSP 的独立消费工程全部通过。
