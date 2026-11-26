# DAO、Table 与统一 Query

## Feature

应用以普通 DAO 持有 Database，领域对象保持普通 Kotlin 类型。Table 定义物理列和默认 decode；
独立 from(table) DSL 与原生 SQL 生成同一种 Query<R> 执行契约。查询不绑定数据库、不缓存结果、
不提供集合式 map/iterator，执行后得到普通 Kotlin 值。KSP 为选中的 Table 列生成等值 find/delete 扩展。

## Design

- Table<R> 继承共享 Columns<R>，在定义内 override decode(Row<R>)；默认 mapper 在字段初始化后延迟构建。
- from(table) 是结构化构造入口，select 确定投影，where/orderBy/limit 只构造新值。
  Table.select/where/insert 是同一实现的简写。投影查询只读，写入从 from(table) 构造。
- Query<R> 是共用的只读执行描述。结构化 SELECT/RETURNING、SQL、显式 include 均进入该契约。
  没有执行器、当前事务或查询结果缓存。基数先于领域构造；RETURNING 不改写写入范围。
- Database 是 model 前端的执行入口，复用 runtime Db/Transaction 生命周期，不引入第二套连接 owner。
  fetchList/fetchOne/fetchOneOrNull/execute，以及仅转发的 listOn/oneOn/oneOrNullOn/executeOn。
- transaction 回调接收同类型的 Database 事务句柄，因此 DAO 构造器始终只依赖 Database；
  事务内使用这个句柄构造 DAO，保留父句柄逃逸、并发、取消、过期和嵌套事务检查。不引入隐式路由。
- @Lookup 标在 Table 的列属性上，生成同包普通 findByX/deleteByX 扩展，参数类型直接来自 Path。
  helper 只构造 Query/Command，不猜唯一性或捕获数据库。不解析属性初始化表达式。
- 移除 @Model 生成的 ModelMeta/Fields/专属查询与更新 builder；保留 @Query 作为可选 SQL DAO 生成能力，
  改为持有 Database 并组合同样的 Query。默认 Table decode 手写，KSP 不向既有声明注入成员。
- 复杂 JOIN/聚合/CTE 使用 SQL，显式批量关系读取继续保留。context parameters 留待后续语法层评估。

## Acceptance

- [x] 手写 Table 内定义默认映射，普通 DAO 只持有 Database，from/表简写/SQL 统一执行并返回领域值。
- [x] 同一查询可在兼容数据库上重复执行并观察新结果；构造不获取连接，Query 没有集合式执行入口。
- [x] select 后仍可过滤/排序/limit，但投影查询不暴露写入；带排序/limit 的源不能静默用于写入。
- [x] NULL、类型、字段归属、shape、基数先于映射，以及 RETURNING 单次执行规则保持。
- [x] Database 事务作用域可交给普通 DAO；回滚、取消、并发、父句柄和过期句柄检查保持。
- [x] KSP Table helper 支持领域 codec 和名称冲突诊断，实际 consumer 与增量修改/删除验证通过。
- [x] SQL DAO 生成和两个示例迁移，完整构建通过，文档明确新 API 与迁移边界。

## Tasks

- [x] 收敛 Table、from、Query、Database 与命令，以及共享关系读取。
- [x] 迁移 KSP 与 DAO consumer，补充生成扩展的编译和增量验证。
- [x] 迁移并运行契约验证，更新用法与整体设计，审查后按已有授权提交推送。

实现：done @ `273f591`，已推送至 `origin/master`。


## Verification

2026-10-28，JDK 23：

```sh
env JAVA_HOME=/path/to/jdk-23 \
  ./gradlew build :examples:quickstart:run :examples:manual-table:run --console=plain
```

通过，全库 69 个测试，零失败、零错误、零跳过。最后一轮受影响的 KSP/consumer 验证实际执行，
已通过且未变化的 runtime/driver/model 验证复用 up-to-date 结果。

- Table/Database 11 项：默认映射、普通 DAO、领域值和 nullable、查询延迟绑定与重复执行、兼容数据库复用、
  投影后 SQL 构造、基数先于解码、无主键对象、冻结/字段归属/shape、写入范围、映射失败及取消回滚、
  父/过期/嵌套句柄拒绝。旧 ModelMeta 和查询 map 测试随对应 API 移除，保留行为迁入这些用例。
- 关系读取 9 项与原生 SQL 7 项迁移到公共 Database/Query，保留分页、隐藏键、预算分批、
  事务/取消、结果形状、参数与标签、SQL 注入值、RETURNING 单次执行和基数契约。
- KSP 共 7 个真实 consumer 功能测试和 2 个词法测试：14 类语言级 API 误用、12 类 lookup 诊断、
  26 类 SQL DAO 诊断，以及自定义值类型/nullable、关键字、导入/接收者名称冲突、独立文件依赖、
  标记增删/源删除和未解析类型延期。测试普通 DAO 无 KSP 编译与实际生成代码执行。
- 两个 SQLite 示例运行通过：quickstart 使用默认 Table 映射、生成 lookup、普通 DAO 与 SQL DAO；
  manual-table 使用无 KSP 的 TeamDao、自定义枚举 codec、显式事务和 LEFT JOIN + COUNT 映射。

审查：Database 的模型级执行接口位于 model 模块，依赖 runtime 的既有执行器，未形成依赖环。
QueryRows 只在执行期间持有缓冲结果，基数通过后才调用构造；Query 自身没有执行结果缓存。
底层 core/runtime/SQLite 和工具链配置无变更，连接、取消清理和事务 owner 只有原来的一套。
生成的扩展依赖公共 DSL；同名成员（含继承）明确拒绝，SQL 终结扩展通过别名引用避免被 DAO 的成员扩展遮蔽。
现有 @Query 的 DTO 自动映射类型限制保留；lookup 直接使用 Table 列类型与 codec，不额外限制为原生标量。

迁移：@Model/专属查询与更新 builder、ResultQuery 及集合式终结入口已移除，需要重编译 consumer；
存储 schema 和数据协议保持，见 [迁移说明](../../model-api.md)。context 语法未接入。
