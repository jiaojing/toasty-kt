# 完善 SQL 数据访问基础

## Feature

吸收 ExoQuery 的执行描述、类型编码、SQL 可观察性和批量执行经验，继续使用普通 DAO、Table/Mapping 与 runOn。
不引入 Kotlin 编译器插件、集合式查询语言、模型序列化依赖或新的 DAO 组织方式。

## Plan

1. 常用 codec：补 Int、Double、ByteArray，以及 UUID、BigDecimal、Instant、LocalDate、LocalDateTime、Timestamp。
   参数、Table、Mapping 共用 ValueCodec；明确 SQLite 存储表示、精度、范围和 nullable 行为。
2. SQL 预览与观测：Database.preview(command) 在连接前返回驱动生成的 SQL、绑定参数和结果列。
   可选 Connector 观测包装记录 SQL 执行耗时和错误，复用真实序列化，不增加连接 owner。
3. 批量写入：batch(items) { item -> 普通写入 Command<Long> } 统一构造批量命令，仍由 runOn 执行。
   驱动复用一个 PreparedStatement/addBatch/executeLargeBatch；明确能力、计数、失败和事务契约。

## Acceptance

- [x] 新类型经 Table CRUD、SQL bind/Mapping 往返；整数越界、非有限浮点和非法存储值明确失败；二进制值不泄漏可变数组。
- [x] 预览不获取连接、不执行 SQL，SQL/参数顺序与真实执行相同，one 的探测行数可见；依赖运行时父键的 include 明确不提供完整预览。
- [x] 观测仅覆盖实际 SQL 操作，报告耗时/失败，不默认打印参数值；普通观测回调异常不替换数据库结果，取消与原始失败语义保持。
- [x] Table/原生 SQL 普通写入可批处理；混合 SQL 形状、读取/RETURNING、预算超限在写入前拒绝；空批次不获取连接。
- [x] 批处理逐条计数保留未知成功计数；独立执行原子提交，失败回滚；已有事务内失败标记 rollback-only，捕获异常后仍不能提交部分批次。
- [x] 现有事务、取消、资源关闭和 KSP 契约保持；quickstart 与完整构建通过。

## Tasks

- [x] 实现常用 codec 与存储类型，补充 SQLite 往返和边界验证。
- [x] 实现纯 SQL 预览与可选执行观测。
- [x] 实现同 SQL 批量写入、事务与能力契约。
- [x] 更新示例和文档，验证审查并按已有授权提交推送。

实现：done @ `7bb31d5`，已推送至 `origin/master`。

实现设计见 [design.md](design.md)。

## Verification

2026-10-29，JDK 23：

```sh
env JAVA_HOME=/path/to/jdk-23 \
  ./gradlew build :examples:quickstart:run --console=plain
env JAVA_HOME=/path/to/jdk-23 \
  ./gradlew :toasty-runtime:test :toasty-model:test :toasty-driver-sqlite:test --console=plain
```

完整构建和 quickstart 通过。审查补充后端非法批量返回与 include 预览验证后，相关模块测试通过；
最终测试报告合计 76 个测试，零失败、零错误、零跳过。现有 KSP 外部 consumer 与增量验证保持通过。

- CodecIntegrationTest 3 项：九种新增 codec 的真实 SQLite Table/SQL 往返、精确十进制 scale/指数、
  时间纳秒、nullable、Int 越界、非有限浮点与严格存储类型，以及二进制/可变 Timestamp 编码快照。
- SqlFoundationIntegrationTest 7 项：无连接预览、参数/SQL 与实际观测一致、单行探测/原生 SQL/RETURNING/include 边界，
  observer 异常隔离和原始错误、同连接一次批执行、逐条计数、空批次、非法命令/SQL 形状/能力/预算，
  失败前缀回滚、捕获错误后拒绝提交、驱动完成后的取消仍回滚；引号/注释中的 RETURNING 不误判。
- BatchCountTest 1 项：JDBC SUCCESS_NO_INFO 保留为 Unknown，零计数、失败状态和缺少计数分别处理。
- WriteBatchContractTest 1 项：后端返回错误响应类型或错误计数数量时，在 commit 前拒绝、回滚并关闭连接。
- quickstart 使用普通 TodoDao.createAll、结构化预览与可选观测，JOIN 统计、关系读取、更新和删除继续通过。
- 当前文档本地链接和 git diff --check 通过；用户已有的 Tables.kt 排版修改保留且不纳入本次提交。

审查：预览与驱动执行共用序列化，观察包装只委托原连接，未引入第二套资源所有权。
批写入通过同一 Planner/Operation/Connector 路径，独立执行复用已有 transaction；失败后 rollback-only 防止捕获异常后误提交。
Unknown 不伪装为行数；TEXT 十进制/时间的数据库比较限制有明确文档。
按用户反馈，One/OneOrNull 和 BatchCommand 提成文件级私有命令类，Query 仅保留构造入口。
新增 ScalarType、Value、Operation 和 ExecResponse case 的外部穷尽分支需迁移重编译，已有三种存储表示不变。
