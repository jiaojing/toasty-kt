# @Query 接口生成

## Feature

在参数化 SQL 与 Mapping 上增加可选 KSP 前端：在接口 suspend 方法上声明 @Query，
生成显式接收 Executor 的实现、绑定代码和 DTO Mapping，无需手写布局或使用运行时反射。

## Design

- toasty.sql.Query(value) 标记接口函数，生成同包 InterfaceImpl(executor)。仅处理顶层、非泛型的 public/internal 接口。
- 函数必须 suspend、abstract、无方法泛型/receiver/vararg；接口可有普通默认方法，但不支持继承查询接口或抽象属性。
- 返回 List<DTO>/DTO/DTO?，或 Long/String/Boolean 标量及其 nullable/列表形式。DTO 使用可访问的非泛型 data class 主构造器。
  List<DTO?>、nullable List、集合/Flow 等未定义形状明确拒绝；DTO 每个构造参数显式映射，不猜默认值。
- DTO 不需 @Model/主键，构造参数或属性上的现有 @Column 定义结果别名。字段沿用现有标量与 nullable codec。
- :name 在编译期按词法转换为 ?，绑定顺序来自 SQL 出现顺序，重复参数重复绑定。
  忽略字符串/标识符/注释中的占位文本，保留 ::，拒绝混入原生 ?/@/$ 参数及无法对应的方法参数。
- DTO 生成私有完整 Mapping，标量复用新增 rows(codec) 单列位置解码；ResultQuery 负责原有基数与纯 map。
- SQL 语义与结果列存在性由后端验证，不构建 SQL 编译器；RETURNING 仍只执行一次，不改写 LIMIT。
- 每接口单文件 isolating，源依赖包含接口、引用 DTO/别名文件，跨轮只保存已生成名称。
  缺失类型返回注解方法到 deferred；DTO 修改/删除和接口删除有真实 consumer 验证。
- KotlinPoet 使用 Spec、NameAllocator、符号引用与字面量工具，公开参数名保留，内部符号避免冲突。

## Acceptance

- [x] 真实 SQLite 上用生成接口完成带参数 JOIN/聚合、DTO/nullable/列表、标量及 nullable 字段读取。
- [x] 重复/乱序参数正确绑定，注释和引用中的 :name 不改写；缺参、多参、混合占位符在 KSP 阶段定位错误。
- [x] 生成实现可使用 Db 或 tx，RETURNING/映射失败与基数/资源/事务保持原有保证。
- [x] 非法接口/参数/返回/DTO 构造及输出名称碰撞有明确编译诊断；内部/默认 package、关键字与辅助名称冲突可编译。
- [x] 增量修改 DTO/SQL 和删除接口时生成物正确变化，不相关输出稳定，多轮缺失类型不提前生成半成品。
- [x] 完整 build 与两个 SQLite consumer 通过，当前文档和下一阶段边界更新。

## Tasks

- [x] 实现注解、命名参数词法解析、KSP metadata 与 KotlinPoet 输出。
- [x] 接入单列标量解码，添加真实 consumer、编译契约与增量验证。
- [x] 更新文档、审查依赖和命名边界，验证后按已有授权 commit + push。

实现：done @ `ec3c514`，已推送至 `origin/master`。

## Verification

2026-10-28，JDK 23：

```sh
env JAVA_HOME=/path/to/jdk-23 \
  ./gradlew build :examples:quickstart:run :examples:manual-table:run --console=plain
```

通过，全库 79 个测试，零失败、零跳过；受影响测试实际执行，未变化任务允许复用缓存。
KSP 测试共 9 个真实 consumer 功能用例和 2 个参数词法用例；新增 26 类非法声明诊断，
以及名称冲突、CR/LF 字面量、默认 package、独立 DTO/别名/SQL 常量变更和删除验证。
新增 2 个真实 SQLite 生成接口用例，覆盖 JOIN/聚合、乱序/重复绑定、nullable/标量/列表、
RETURNING、调用方及基数失败回滚、父 Db 逃逸拒绝和过期 tx 拒绝。两个示例均运行通过。

审查：接口实现只组合已有 sql()/Mapping/ResultQuery，没有反射、运行时代理或第二套连接/事务路径。
新增 rows(codec) 通过协议中的单列位置结果复用驱动严格解码；普通具名 Mapping 的标签规则保持。
处理器先完整解析接口再输出，延期时返回注解方法，不保存跨轮 KSP 符号；多源 isolating 关联经实际 consumer 验证。
生成名称使用 KotlinPoet 的 NameAllocator 和别名引用，SQL/列标签字面量共用已有工具。

工具链限制：Kotlin 2.4.21 修改独立 typealias 的底层类型后，可能缓存旧接口 JVM 签名；
已在不含 KSP 的最小工程独立复现。测试仅在该 ABI 变化后 clean，普通 DTO/SQL 修改与删除仍使用增量构建。
未解析类型最终由 Kotlin 编译失败，不输出含虚构类型的半成品。首轮不支持 @Execute、查询接口继承、
集合参数展开、自定义参数 codec 或离线 SQL 语义验证。此历史 API 已移除，替代方式见 [模型 API 迁移](../../model-api.md)。
