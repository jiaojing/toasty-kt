# KSP 与代码生成选择

2026-10-28 核对官方文档与发布源码。本项目采用 **KSP2 读取符号 + 类型化模型元数据 + KotlinPoet 输出辅助代码**。
当前插件为 KSP 2.3.12；KotlinPoet / kotlinpoet-ksp 为 2.4.0，只属于处理器依赖。

## 对照项目

| 项目 | 实际方式 | 本项目参考点 |
| --- | --- | --- |
| Ktorm | KSP → TableMetadata/ColumnMetadata → 多个 Generator → KotlinPoet FileSpec | 将解析、规则与声明生成分开，明确输出依赖 |
| Moshi | KSP 读取类型，KotlinPoet 构建 adapter，并关联原始 KSFile | TypeName、NameAllocator、分离的生成器与 KSP interop |
| Arrow Optics 2.2.3 | KSP → ADT/Focus/Target → Snippet 字符串模板 | 按生成目标组织元数据和生成逻辑；字符串模板本身不等于 demo |
| Exposed 本地参考版本 | 手写 Table/DAO；另有 IDE 代码生成工具 | Kotlin DSL 实现参考，核心框架没有 KSP 处理器 |

Ktorm 的处理器会将 FileSpec 格式化后输出；我们直接使用 KotlinPoet KSP interop 的 writeTo，
由 originating KSFile 保持每 Table 单文件的 isolating 依赖。

一手源码：

- [Ktorm Processor](https://github.com/kotlin-orm/ktorm/blob/master/ktorm-ksp-compiler/src/main/kotlin/org/ktorm/ksp/compiler/KtormProcessorProvider.kt)
- [Ktorm FileGenerator](https://github.com/kotlin-orm/ktorm/blob/master/ktorm-ksp-compiler/src/main/kotlin/org/ktorm/ksp/compiler/generator/FileGenerator.kt)
- [Moshi Processor](https://github.com/square/moshi/blob/master/moshi-kotlin-codegen/src/main/java/com/squareup/moshi/kotlin/codegen/ksp/JsonClassSymbolProcessorProvider.kt)
- [Arrow Optics 2.2.3 官方源码包](https://repo.maven.apache.org/maven2/io/arrow-kt/arrow-optics-ksp-plugin/2.2.3/arrow-optics-ksp-plugin-2.2.3-sources.jar)
- [Exposed IDE 插件说明](https://www.jetbrains.com/help/idea/exposed.html)

## KSP2 与 KCP

KSP2 是 KSP API 的新实现，基于 Kotlin Analysis API；处理器仍使用 SymbolProcessor / Resolver。
它不是另一个名为 ksp2 的 Gradle 插件。当前 KSP 官方仓库已说明 KSP1 被移除且不再支持。

| 能力 | KSP2 | 自定义 Kotlin Compiler Plugin（KCP） |
| --- | --- | --- |
| 读取类、属性、注解、泛型等声明 | 支持 | 支持，接入层次不同 |
| 生成独立辅助源码 | 适合 | 可合成声明/IR，未必输出 .kt |
| 检查或改写任意函数体、表达式 | 不支持 | 可通过相应 FIR/IR 扩展实现 |
| 给现有类合成真实成员或改变语义 | 不支持，生成扩展/独立类 | 可实现，可能需要额外 IDE 支持 |
| 编译器版本维护 | 由 KSP API 隔离实现细节 | 无稳定 API，通常需要针对编译器版本适配 |

Kotlin 官方建议先检查 KSP 或外部 lint 能否覆盖需求，自行开发 KCP 是最后选项。
这条建议针对插件作者；使用官方维护的 serialization、Compose 等插件是另一回事。

我们通过字段 Path 和普通 Kotlin 调用构造 AST，KSP 只生成普通 Table 列扩展，运行时共用手写 API。
这些需求适合 KSP2。只有未来确实需要分析普通 lambda 的表达式、合成原类成员或改变语言语义时，
才重新评估自定义 KCP。KotlinPoet负责源码组织，与这项选择正交。

官方依据：[KSP 概述](https://kotlinlang.org/docs/ksp-overview.html)、
[KSP2 实现说明](https://github.com/google/ksp/blob/main/docs/ksp2.md)、
[KSP1 状态](https://github.com/google/ksp)、
[编译器插件选择](https://kotlinlang.org/docs/compiler-plugins-overview.html)。

## 本项目生成约束

- 解析器读取 Table 列的 Path 类型和注解，保存 ClassName/TypeName；不解析初始化表达式或用户函数体。
- @FindBy / @DeleteBy 分别为列生成 findByX/deleteByX 普通扩展，可单独使用；返回 Query<T>/TableMutation<T>，后者仍是 Command<Long>，不持有数据库。
- 参数类型来自列声明，继续复用列的 codec；默认 Table.decode 手写，Model 不需要注解。
- 旧 @Model / ModelMeta / Fields / 专属查询与更新 builder 已移除，见 [迁移说明](model-api.md)。
- FileSpec/FunSpec 组织扩展声明，CodeBlock 组织函数体。
- 类型、名称和成员使用 %T/%N/%M，内部名称通过 NameAllocator 避免冲突。
- public 字段名和 API 名不改写，保留 KotlinPoet 的关键字转义。
- originating KSFile + aggregating=false 关联输出；多轮处理仅保留生成名称状态。
- 真实外部 consumer 验证编译成功/失败、修改/删除 Table、标记列后的增量输出，生成结果不依赖 KotlinPoet 运行时。

更多：[KotlinPoet KSP interop](https://square.github.io/kotlinpoet/interop-ksp/)、
[KotlinPoet 的代码块边界](https://square.github.io/kotlinpoet/code-control-flow/)。

## 构建接线

```kotlin
plugins { alias(libs.plugins.ksp) }
dependencies {
    implementation(project(":toasty-model"))
    ksp(project(":toasty-ksp"))
}
```

```kotlin
object Teams : Table<Team>("team") {
    @FindBy @DeleteBy val code = string("code", key = true)
    val name = string("name")
    override fun decode(row: Row<Team>) = Team(row[code], row[name])
}

val query: Query<Team> = Teams.findByCode("dev")
val team = query.oneOrNull().runOn(database)
val removed = Teams.deleteByCode("dev").returning().oneOrNull().runOn(database)
```

@FindBy 仅生成 find，@DeleteBy 仅生成 delete，同一属性可同时标注。无需 @field:，不改变 Model。
只为标注属性生成；支持顶层 public/internal Table object、可访问 val Path 列、领域值和 nullable。
find 始终返回 Query，默认运行返回列表，单行期望通过 one()/oneOrNull() 构造，再统一 runOn；不猜 key=true 或 unique=true 的初始化表达式。
无 KSP 的使用者可手写相同扩展；普通 DSL 与 Table.decode 无需生成器。
非法 owner、非 Path/可变/私有列、成员或扩展名称冲突明确诊断。
删除标记或源文件会移除对应输出；未解析列类型延期，不输出半成品。

KSP 不能向原 object 注入 override，也不负责分析 decode/codec 函数体。
自定义类型只要有合法的列 codec，即可生成辅助扩展。SQL 和 DTO Mapping 直接写在普通 Kotlin 代码中。

生成结果就是普通扩展函数（以同时标注的 code 为例）：

```kotlin
fun Teams.findByCode(value: String): Query<Team> =
    from(this).select().where { Teams.code eq value }

fun Teams.deleteByCode(value: String): TableMutation<Team> =
    from(this).where { Teams.code eq value }.delete()
```

生成文件为同包 TeamsHelpers.kt。可运行实例见
[Tables.kt](../examples/quickstart/src/main/kotlin/toasty/example/Tables.kt)：id 同时生成两种，email 只生成 find，enabled 只生成 delete。
