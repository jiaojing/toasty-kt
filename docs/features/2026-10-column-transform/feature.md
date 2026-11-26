# 通用列值转换

## Feature

将现有 ValueCodec.transform 接到列定义上，以 string("type").transform(decode = ..., encode = ...) 声明领域字段。
枚举、value class 和普通领域类型共用同一机制；JSON 接线和枚举便利函数不在本次范围。

## Design

- Table 的 Path.transform 返回 Path<S, D>，Columns/Mapping 的 Field.transform 返回 Field<S, D>。
  两个方向使用与 ValueCodec.transform 相同的命名与语义：encode(D) → T，decode(T) → D。
- 复用定义阶段的列替换机制，保留名字、存储类型、空性、列顺序和 key/auto/unique；不重建存储列。
  旧句柄失效，schema、完整 mapper 或字段投影冻结后禁止修改；失败不得改变原声明。
- transform(...).nullable() 对 SQL NULL 绕过内部转换；nullable().transform(...) 显式把 nullable 源值交给转换函数。
  组合次序保留现有 ValueCodec 语义，不根据 Kotlin 类型推断或重写数据库空性。
- Field.codec 提供只读的既有 codec，供 SQL bind/rows 和 Mapping 复用；旧句柄访问仍拒绝。
- 查询条件、写入、RETURNING、冲突更新、批写和关系 key 均沿用已有 Path/Codec 与存储 AST。
  Table.decode 继续只负责 Row → Model。没有 enum 专用 AST、驱动规则、全局注册或反射映射。
- 保持 column(name, codec) 的定义阶段访问范围，不为暂缓的 JSON 扩展开放新的注册接口。

## Acceptance

- [x] Table/Mapping/Columns 的转换与链式组合正确，nullable 两种次序、旧句柄、冻结和跨表替换明确验证。
- [x] SQLite/PostgreSQL 共享契约覆盖 value class、枚举、条件、写入、投影、RETURNING、冲突与批写。
- [x] SQL bind/rows 复用转换列的 codec，转换异常保留且事务回滚与资源归还正常。
- [x] 示例使用通用转换；KSP 与独立消费验证领域类型。
- [x] 全量验证通过，文档、审查、提交推送与交付记录完成。

## Verification

以下为该阶段的历史记录，测试总数包含后来移除的应用案例；当前验收命令见 [消费文档](../../consuming.md)。

- JDK 23 下 `./gradlew build :examples:quickstart:run --console=plain` 通过；184 项测试，0 failure/error/skipped。
- 新增 5 项定义契约：主键/自增/唯一列与链式转换、schema/投影冻结、外来/计算字段拒绝、
  Columns/Mapping 布局与类型、nullable 次序/回调执行范围/异常原样传播。既有 nullable 契约继续通过。
- 两项新增共享 SQL 契约在 SQLite/PostgreSQL 共运行 4 项，验证自增 value class 主键、唯一领域字段、
  枚举文本、可空转换、条件绑定、批写、聚合投影、冲突更新、RETURNING、删除和原生 SQL Mapping/codec 复用。
  解码失败后可继续读取；显式事务中先写再解码失败会回滚，并能复用数据源连接。
- 新增一项 KSP 真实编译契约：转换后的 value class 主键/唯一字段、枚举和可空字段生成正确参数；
  传入原始 Long/String 的三个非法调用无法编译。无需修改处理器实现或增加注解。
- 两个独立 Maven 工程在有/无 KSP 下运行转换列、枚举查询和 Mapping，并复用字段 codec 绑定原生 SQL。
  正常运行时依赖仍不包含测试、KSP、KotlinPoet、序列化库或连接池。
- 双后端案例及 quickstart 通过，枚举未知值的错误传播保持。

## Review

- 实现复用 ValueCodec.transform 与已有 replace/freeze；仅在 model 增加定义修饰与公开只读 codec。
  TableBuilder 的冻结检查由注册、nullable 和 transform 共用，schema 冻结后不允许单独替换 mapper。
- Path/Field 保持各自能力；没有 enum 专用存储类型、反射构造、全局注册或新的 Operation/驱动分支。
  codec getter 继续检查旧句柄失效，不允许通过读取 codec 绕过定义替换规则。
- 两个 nullable 组合方向与原 ValueCodec 一致，不推断或静默改写 SQL NULL；
  存储比较与领域转换分开，文档明确排序/聚合等按存储表示执行。
- 测试验证真实结果、类型拒绝、定义不变量和资源/事务行为，不以内部类名或格式作为契约。
- 未引入 JSON 模块、工具链或新运行时依赖。文档本地链接和 diff 检查通过。

## Delivery

- 实现提交：`9c5386e`，已推送至 origin/master。
- 当时 184 项测试、quickstart、双后端案例、KSP 和有/无 KSP 的独立消费工程全部通过。
