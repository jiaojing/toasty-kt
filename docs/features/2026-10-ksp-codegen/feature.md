# KSP 生成器结构化整理

## Feature

从 Ktorm、Moshi、Arrow 的实际生成器和官方 KSP2/KCP 文档校正生成方式，
以 KotlinPoet 替换手写整份 Kotlin 文件，保留现有公开 API、模型规则及运行时执行边界。
研究、选择与生成约束见 [KSP 设计说明](../../ksp.md)。

## Acceptance

- [x] 字段和模型类型使用 KSP → ClassName/TypeName，不拼接类型源码。
- [x] 声明采用 KotlinPoet Spec；动态名称、成员和字面值使用对应占位符。
- [x] 关键字、泛型同名类型、import/内部 helper 冲突、默认 package 与 internal 模型可真实编译。
- [x] 表名和列名中的引号、美元符、CR/LF 在生成后保留原值。
- [x] 每模型单文件的 isolating 生成、修改和删除行为保持，输出关联原始 KSFile。
- [x] 原有生成 API、32 个预期编译失败场景及两个 SQLite consumer 继续通过。
- [x] KotlinPoet 仅为处理器依赖；独立编译 fixture 使用完整的处理器运行 classpath。

## Tasks

- [x] 核对 Ktorm、Moshi、Arrow、Exposed 与官方 KSP2/KCP 资料。
- [x] 实现类型化 metadata、Spec 生成、NameAllocator 和 originating source 输出。
- [x] 通过编译、增量、字面值运行检查及完整回归。
- [x] 更新文档，按已有授权 commit + push。

实现提交：`cda3a94`，已推送至 `origin/master`。

## Verification

2026-10-28，JDK 23：

```sh
env JAVA_HOME=/path/to/jdk-23 \
  ./gradlew clean build :examples:quickstart:run :examples:manual-table:run --console=plain
```

通过，共 57 个测试，零失败、零跳过；KSP 6 个功能测试包含原有 32 个预期编译失败场景。
新增真实 consumer 覆盖 R/D 类型变量同名、Query/Path/Codecs 导入冲突、内部 helper 名冲突、
默认 package 的 internal 模型，并执行生成代码检查 CR/LF 的精确表名和列名。
原有增量测试覆盖修改、删除模型及不相关输出稳定；两个 SQLite 示例完成 CRUD、事务和关系读取。
未变化任务允许使用 Gradle 构建缓存。

源码检查确认无 appendLine 文件拼接或自定义标识符转义，生成的 consumer 源码无 KotlinPoet 引用。
Operation/Connector、存储 schema、模型注解和公开生成 API 保持原契约；生成文件的 imports/格式发生变化。
