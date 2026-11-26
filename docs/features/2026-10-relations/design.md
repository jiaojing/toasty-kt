# 生成更新与批量加载设计

## 更新入口

保留命名参数 create 和通用 update { changes -> ... }。KSP 为每个模型生成 Query<R> 子类与 Update，
生成查询在 where/orderBy/limit/select/map 后保留具体类型，支持 .update().字段(value)。
公共 ModelUpdate 保存不可变的显式赋值快照，生成字段方法只记录赋值，执行仍使用原 Query.update/Mutation。
无需扩展函数 import，也不改变应用模型。新增生成类型名称统一做碰撞检查。

## 关系入口与领域输出

hasMany(parentKey, childrenQuery, foreignKey) 声明单层关联。父键必须非空、唯一；外键允许 nullable。
Query.include 返回有 parent/children 的 Related 视图，map 显式构造领域 DTO，不反射修改原模型。
子查询可过滤、排序、投影及映射，限定每父数量需要独立语义，首轮拒绝子查询的全局 limit。
父/子 SQL 投影自动附加需要的内部关联键，用户 mapper 只接收原本声明的列。
关系元数据及领域解码归 model，Runtime 仅理解表/列、Value 和存储语句之间的数据依赖。

## 执行计划

新增存储层 BatchReadPlan：父 SELECT、父输入键、子 SELECT 模板、子匹配键。
Runtime 执行父查询、提取并去重非空键、以 IN 分批执行子查询、按存储 Value 分组，返回缓冲结果。
第一轮使用明确的二阶段计划，不引入通用 HIR/MIR 或任意执行闭包。
Connection 只接收既有 QuerySql/Transaction Operation；分组与领域构造不下放适配器。

Capabilities 声明绑定参数预算。Planner 验证基础语句、列类型、投影、子 limit 和剩余参数预算，
之后才租用连接；子查询的固定参数消耗也计入预算。SQLite 发布保守的 999 参数预算。
空 IN 为 false，列表中的 NULL 保留 SQL 三值语义。批量关系只使用非空、去重键。

Db 的批量读取复用 transaction 生命周期，先规划再连接；已有 tx 在一次 gate 持有期间完成整个计划。
同一连接本身不等同一致快照；当前 SQLite 在事务中读取，未来后端须明确自身事务隔离语义。
map 在缓冲的计划结果上执行；single/singleOrNull 按父记录数检查后才调用父/子/聚合 mapper。

## 验证与兼容

保留现有源码入口及所有测试。KSP 生成类型新增 Query/Update，实验性产物 consumer 需要重新构建。
真实 SQLite 和记录连接覆盖查询数量、预算分批、隐藏键、NULL、分页、取消/失败与事务复用。
真实外部 Kotlin consumer 验证 generated builder 及关系/IN 的类型安全，并保留增量生成检查。
自定义 Executor 可继续只实现单语句，新批量方法默认 UnsupportedFeature；需要支持时可通过公开的
BatchReadResponse 构造带 shape 的缓冲结果。模型层校验父/子 shape 后才进行领域构造。
