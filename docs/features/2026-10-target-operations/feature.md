# 目标范围与写入返回结果

## Feature

落实用户确认的“目标范围 → 操作 → 结果 → 执行”。保持 where → update/delete，
补齐 UPDATE/DELETE RETURNING，并让所有 Table 写入共享返回结果的语义。

## Design

- DSL 构造 SQL 描述；where/select/orderBy/limit 填写相应 SQL 子句，不按调用顺序建立关系运算管道。
  子句语义固定；读取支持独立子句的部分换序，连续 where/having 用 AND，orderBy 追加，limit 后值覆盖。
- From 确定目标范围；update 固定赋值，delete 固定删除目标。生成写入后没有 where/orderBy/limit 入口。
  有排序、分页、分组或 HAVING 的源继续拒绝 bulk mutation，不静默丢弃范围限制。
- TableMutation<S> 是带默认模型映射的普通 Command<Long>，默认执行返回影响行数；
  returning() / returning(path) / returning(paths...) / returning(projection) 返回统一 Query<R>。
  保留 TableInsert<S> 名称并继承同一实现，不为更新和删除各复制一套返回结果 API。
- returning 复制写入描述、只选择物理返回列；默认映射/Row/RowMapper/投影 map 复用现有路径。
  计算与聚合 RETURNING 不在此次范围；需要相应表达式时使用参数化 SQL。
- one/oneOrNull 只检查返回基数，不改变写入目标，不加 LIMIT，不重复执行写入。
  自动提交的写入不会被后续基数/映射异常撤销；显式事务中的异常传播则回滚整个事务。
- @DeleteBy 返回同一 TableMutation，生成辅助函数保持普通删除入口的返回能力，无新 KSP 注解或专用查询类型。
- RETURNING 能力检查继续在 I/O 前完成。普通计数写入仍能 batch；返回行的写入继续不能进入 batch。
- 本轮只做目标与返回能力收敛；DISTINCT/OFFSET、冲突写入、SQL 列表参数后续分批推进，Spring 事务适配继续搁置。

## Acceptance

- [x] SQLite/PostgreSQL 验证更新返回新值、删除返回旧值、默认映射/标量/nullable/多列/DTO 与零行。
- [x] 多行 one 不缩小写入范围；构造与 preview 无 I/O，执行一次，返回能力不支持时连接前失败。
- [x] 映射在缓冲后执行；显式事务中的基数/映射异常回滚，旧领域对象仍为快照。
- [x] 目标复用与分支独立；读取子句换序仍构造一条 SQL；有界写入与非物理投影明确拒绝。
- [x] 非返回 batch、KSP 与独立消费、全量 build 和 quickstart 通过。
- [x] 更新设计/迁移/使用文档，审查后按既有授权提交推送并记录 SHA。

## Verification

- JDK 23 下 `./gradlew build :examples:quickstart:run --console=plain` 通过，共 152 项测试，0 failure/error/skipped。
- 两驱动新增 3 项共享契约：写入的默认/标量/nullable/Row/DTO 返回、严格基数与显式事务、
  目标分支复用和 SQL 子句换序；SQLite/PostgreSQL 运行相同 API 与断言。
- 模型契约验证 preview 无 I/O、能力拒绝、typed NULL 参数、执行一次、不缩小范围、
  非物理/跨根返回拒绝、batch 兼容，以及返回模型的构造时机与异常/取消回滚。
- KSP 真实消费编译验证 delete helper 的 returning 和原 Command<Long> 类型兼容；
  更新/删除操作后追加 where 的代码明确编译失败。
- 两个独立 Maven 消费工程（无 KSP / 有 KSP）完成更新返回模型、标量、JSON 可空值和删除返回模型。
  quickstart 的 renameAndGet 与生成删除 helper 展示相同链路；既有 rename/普通删除计数用法保留回归。
- 文档本地链接检查和 diff 检查通过。

## Review

- 公共顺序保持目标 → 操作；没有新增 update().where()，没有按方法位置自动生成子查询或转换过滤层级。
- 只新增 TableMutation<S> 一种共用结果描述，TableInsert<S> 保留已有名称与方法能力，
  没有给每种操作、每种返回结果各建一种 Query 或复制执行逻辑。
- returning 复制底层 Statement，原命令仍可按受影响行数执行；新结果复用既有 QueryReader 和基数检查。
  核对 core/Operation、runtime、JDBC 与驱动均无改动，能力检查、资源归还和事务所有权保持。
- 新增契约针对实际数据库效果、编译能力边界和无 I/O 保证；保留已有 NULL、batch、快照、
  事务取消及独立消费回归，没有为 API 排版或类名编写实现镜像测试。
- 公共方法返回类型与 KSP 输出变化要求消费者重新编译，迁移说明已更新；没有改变存储数据和 schema。

## Delivery

- 实现提交：`4333e8f`，已推送至 origin/master。
- 完整构建、152 项测试和 quickstart 通过，设计与迁移说明同步交付。
