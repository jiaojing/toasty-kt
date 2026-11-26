# 模型映射与生成契约

## 决策

新增 `toasty-model` 和 `toasty-ksp`。模型层依赖 Runtime/Core，KSP 是编译时前端，
数据库适配器对这两层均无依赖。版本由 version catalog 统一，Kotlin 继续使用 2.4.21。

`@Model(table = "users", name = "Users") data class User(...)` 生成同包的 `Users` descriptor
和 `UserFields`。默认 descriptor 名为 `UserModel`，默认表名为类名的 snake_case。
模型只支持顶层 public/internal data class，主构造参数为 val，且必须有一个非空主键。
初期只支持 Long/String/Boolean 的标量与 nullable，非法结构直接诊断，不静默忽略字段。
`@Key @Auto` 仅允许非空 Long；`@Column` 重命名物理列，`@Unique` 同时生成唯一查询入口。
注解使用 BINARY retention 和明确的参数/属性目标，支持跨编译单元元数据，不依赖反射。

## 模型 schema 与 lowering

`ModelSchema` 持有稳定的模型标识、物理表和逻辑字段到列的映射。
首期支持一逻辑字段映射一列；模型层负责将逻辑路径变为 ColumnId，并用生成 codec 解码结构行。
字段路径 `Path<M, T>`、`Predicate<M>` 与赋值集合保持不变型，防止跨模型和错误值类型被泛型扩大为 Any。
Query 不持有会话；执行时检查已注册 schema 与模型定义一致，然后生成普通存储 Statement。

`ValueCodec<T>` 拥有类型、编码和解码语义；nullable codec 将 null 映射为 Value.Null。
字段路径构造由 Fields 的受保护工厂负责，校验所选 codec 与 schema 类型一致。
模型行读取按路径校验归属和位置，数据库结构值不会作为 Any 暴露给模型 consumer。

## 查询与写入

ModelMeta 负责字段、主键和解码，提供 all/where/findById。
查询对象不可变，where 可组合；all/single/singleOrNull/firstOrNull 在显式 Executor 上执行。
投影显式提供字段路径和内存映射函数，SQL 只选择这些列，不解析任意 Kotlin lambda。
排序和 limit 对读取生效；带这两类修饰的查询在 update/delete 时明确拒绝，避免静默扩大写入范围。

生成 create 函数排除自动列；非空必填字段使用必填 Kotlin 参数，nullable 参数默认 null。
Kotlin 构造参数已有默认值也不等于数据库默认值，首期生成 create 仍要求非空字段。
create 用 RETURNING 解码新模型；不支持 RETURNING 的后端由既有能力检查拒绝。
更新块通过 `changes[path] = value` 记录显式赋值，返回影响数量；旧模型保持不变。
不做实体 dirty tracking、全模型 save 或属性访问触发的 I/O。

Runtime 增加 `Executor`，由 Db 与 Transaction 实现；模型层只通过此接口执行 Statement，
事务所有权、取消、提交和关闭规则沿用执行内核，不在生成代码中复制。

## KSP 与验证

每个模型使用 CodeGenerator 生成一个独立文件，Dependencies(aggregating = false, source)。
每轮只处理未生成且已解析的模型；未解析符号 defer，结构错误用 KSPLogger.error 定位到声明。
生成名称碰撞、未知字段类型、可空/复合主键、非法 Auto 和不可访问构造器给出明确错误。
生成层现已采用 KotlinPoet Spec 和 KSP interop，使用类型/名称/字符串占位符与自动 imports，
内部名称经 NameAllocator 分配，不依赖用户 imports。研究与约束见 [KSP 设计说明](../../ksp.md)。

用手写 descriptor 的真实 SQLite 测试先固定模型契约；quickstart 使用实际生成代码。
Gradle TestKit 通过独立临时 consumer 验证编译失败、诊断和增量行为，避免依赖不匹配的第三方编译测试框架。
编译测试依赖构建出的 jars，不在子构建中回调当前工程，避免递归任务和锁争用。

## 兼容与恢复

存储 Statement/Operation/Connector 契约保持兼容；现有执行内核测试继续运行。
新增 Executor 是 Db/Transaction 的公共能力，不新增默认数据库或全局事务。
模型 API 当前为实验性。尚未实现的关系和复杂类型在代码生成时明确拒绝。
