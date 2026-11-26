# 手写定义与统一结果映射

## 决策

在 `toasty.model` 中提供正式的 `Table<Self>` 定义入口。Table 描述物理字段，
可以没有主键，查询不依赖 data class。需要领域对象时显式提供 mapper 或 codec。
KSP 是可选前端；生成模型继续保留 ModelSchema 的逻辑字段映射和主键约束。

公共 TableBuilder 拥有列构造、重复列和冻结规则。手写 Table 与 KSP 发出的 tableDefinition
调用复用同一 builder，最终产生现有 TableDef。ModelMeta 与 Table 实现共同 SchemaSource，
schemaOf 支持混合注册不同表的两类定义，重复逻辑/物理定义明确拒绝。

Table 的 root 使用显式稳定标识，不依赖 KClass 或类名反射。类型参数 Self 与扩展函数的 receiver
保留具体字段作用域；不通过 unchecked self cast 把 Table 强转成子类。
列只能在定义构造期间注册。schema 注册或首次查询冻结定义，列注册和冻结保持串行。

## 结果与映射边界

- ValueCodec<T>：单个数据库值与 Kotlin/领域值之间的双向转换；transform 接收显式 encode/decode。
- Row<Root>：带投影布局的结构行，通过 Path<Root, T> 返回 T；检查归属、列是否已选择和 codec 类型。
- RowMapper<Root, Domain>：声明输入列及非挂起的构造函数，可复用在读取和 RETURNING。
- ResultQuery<Root, Result>：缓冲结果的解码、map 和 all/single/singleOrNull/firstOrNull 基数契约。
- Query<Root, Scope, Result>：不可变的过滤、排序、限制、投影与 mutation 构造，复用 ResultQuery 执行。

map<Domain> 是显式的 Kotlin 函数，不按属性名自动反射填充构造器。
普通 map 组合现有结果变换，保留已有 SQL 投影；声明列的 RowMapper 可以裁剪投影。
读取未选择的列在 Row.get 处拒绝；不能通过解析用户 lambda 提前猜出它读取哪些列。
领域构造失败保留原失败，不吞取消，不伪装成 NULL 或未找到。

single/singleOrNull 先检查原始记录数，再调用 mapper。对 SELECT 至多探测两行；
对写入 RETURNING 不追加读取限制，不重复执行写入。单行 NULL 仍是一行，single 可返回 null。
standalone 查询在适配器关闭 result set 和连接后映射，事务查询保持现有事务连接所有权。

## 写入

Table.insert 使用 Changes<Self>，返回影响行数；缺少必填值由既有 Planner 在连接前验证。
insert.returning 可以选择列或 RowMapper，并复用 ResultQuery 返回领域对象/生成键。
KSP create 保留必填参数的编译检查，同时复用相同结果映射路径。
Query 的 update/delete 保留原有过滤，并拒绝已有 order/limit，避免写入范围被静默扩大。

映射与数据库执行是两个步骤：standalone 写入自动提交后，RETURNING 的领域构造失败不会撤销已提交数据。
需要“写入与构造都成功才提交”时，用显式 db.transaction 包住返回映射；不自动补偿已提交写入。

## 兼容与演进

Operation、Connector 和存储 Statement 不变。
ModelQuery、ProjectedQuery 与 ModelRow 保留源码入口，通过别名复用通用 Query、ResultQuery 和 Row。
ModelMeta 解码和 KSP 的 create/findByX 调用方式保持兼容。
这些 API 尚未发布稳定产物，别名收敛会改变部分 JVM 类名，本轮验证源码及现有 consumer 重新构建。
现有数据库 schema 不发生变更。

本轮先完成手写定义和结果映射，再进入关系计划；不叠加第二套 SQL 执行器或实体缓存。

## 验证

真实 SQLite 覆盖无主键表、手写 CRUD、NULL、RETURNING、领域值类型、mapper 基数/失败和事务回滚。
Gradle TestKit 增加不应用 KSP 的独立 consumer，验证手写字段与结果读取的编译安全。
保留现有手写 descriptor、KSP 编译与增量、Connector 生命周期回归。
