# 基础列简写与 nullable 修饰

## Feature

内建列使用 long/string/boolean/int/double/bytes 定义，可空列统一采用用户选择的链式 .nullable()。
Table 保留 Path<S,T?> 的过滤/赋值能力，Mapping/Columns 返回 Field<S,T?>，领域 codec 继续通过 column(name, codec) 接入。

## Design

- 补齐 Int/Double/ByteArray 简写，与现有 codec 完全等价，不更改物理存储类型；Int 继续使用 LONG 存储并校验解码范围。
- nullable 是定义作用域内的修饰，创建新的类型化字段并原位替换声明，保留列顺序和 unique。
  Table 同步更新 schema；主键/自增列不允许转可空，失败不修改任何声明。
- 旧字段句柄失效，显式失败而非更换泛型后强转。Field 状态为 declared/frozen/replaced。
  schema、完整 mapping 或字段被投影使用后，禁止更改其空性；部分投影只冻结涉及的字段。
- 修改在布局与字段锁内检查并完成，避免 schema 和 layout 一边成功、一边失败。
  nullable 修饰仅用于定义阶段，结果映射和执行阶段不修改元数据。
- 既有 column(name, Codec.nullable()) 保持兼容；新示例、KSP 与独立消费验证采用链式写法。
- 聚合表达式/GROUP BY 的边界另行设计，本次不混入查询能力扩展。

## Acceptance

- [x] 基础列声明使用 int/string/long 与链式 nullable，Schema/NULL/Int 语义不变。
- [x] Table、Mapping、逻辑 Columns 以及领域 codec 的链式可空类型正确，无重复注册或列顺序变化。
- [x] 冻结、旧句柄、外部布局和主键修改明确拒绝，失败后原定义仍可用。
- [x] KSP 生成辅助函数与独立 Maven 消费可编译运行，nullable 仍是 Path 而非退化为 Field。
- [x] 两个驱动的共享契约、quickstart 和全量构建通过，更新文档并按授权提交推送。

## Tasks

- [x] 实现修饰生命周期与基础类型简写，更新调用示例。
- [x] 完成布局/DDL/投影/KSP/独立消费验证。
- [x] 文档、审查、提交推送。

## Verification

以下为该阶段的历史记录，测试总数包含后来移除的应用案例；当前验收命令见 [消费文档](../../consuming.md)。

- JDK 23 下 `./gradlew build :examples:quickstart:run --console=plain` 通过，共 138 项测试，0 failure/error/skipped。
- 新增 4 项生命周期契约，覆盖替换/列顺序/唯一约束、投影和 schema 冻结、主键与外部 owner 失败原子性、逻辑布局空值映射。
- 复用已有 Int 边界/二进制快照、Mapping、两驱动 JSON/NULL、日志批写入与事务断言验证新写法的行为。
- KSP functional test 的可空 FindBy/DeleteBy 列使用 string(...).nullable()；独立 POM/Gradle metadata 消费者使用
  column(..., JsonCodec).nullable()，均构建运行通过。
- 审查锁顺序和定义/执行边界，字段替换 helper 保持 internal；没有增加运行时 schema 修改、类型强转或新的查询 DSL。
  既有 codec.nullable() 和物理存储表示保持。
- 文档本地链接和 `git diff --check` 通过。

## Delivery

- 实现提交：`1fa94d4`，已推送至 origin/master。
