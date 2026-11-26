# PostgreSQL / SQLite 可接入候选版

## Feature

把当前已经闭环的 API 收敛成可供独立业务工程接入的 0.1 候选版。
完整路线图与停止线见 [路线图](../../roadmap.md)。本轮不再扩大 DSL、后端或生成能力。

## Scope

- 已有 PostgreSQL/SQLite 功能和公共执行边界作为首版范围。
- 核实 JVM 17 基线，复用全部契约在最低运行时执行，构建/处理器环境保持独立。
- 构建版本可以显式传入；验证 Maven 仓库按版本隔离，候选坐标可独立消费。
- 提供统一里程碑验收与可移交的文件 Maven 仓库包，包只在验收成功后生成。
- 支持矩阵、发布/消费方式、兼容策略和限制有同一份可查文档。
- 外部仓库发布、真实业务库修改、MySQL、Spring 和 JSON 便利接线不在本次范围。

## Acceptance

- [x] 现有完整契约在构建 JDK 和 JDK 17 上通过，独立应用确认实际 Java 运行时。
- [x] Kotlin/Java 生产代码限制在 Java 17 API 与字节码基线，不只设置 JVM target。
- [x] 有/无 KSP 的独立 Maven 工程使用同一指定候选版本通过，正常依赖仍隔离测试/处理器/池。
- [x] verifyMilestone 提供统一验收入口，mavenBundle 仅在验收成功后产出版本隔离的 Maven 包。
- [x] 使用说明、支持矩阵、版本策略和完整路线图更新，已完成/待接入如实标明。
- [x] 自审、验证与提交推送完成，记录候选版本、实现 SHA 和产物位置。

## Tasks

- [x] 核对现有范围与实际 DAO 来源，确认首个里程碑只包含 PostgreSQL/SQLite。
- [x] 写明 M0 → M1 → 业务试点 → 稳定基线，以及独立 MySQL 里程碑。
- [x] 最低运行时与独立消费的验证接线。
- [x] 固定版本、统一门禁与 Maven 包交付。
- [x] 运行完整验收并更新接入/版本文档。
- [x] 按已有授权 commit/push，回写交付。done @ 0d9c1e0

## Design

沿用现有 Maven publication 与共享契约，不新增生产运行时或编译插件。
最低运行时测试复用现有测试类；Gradle/KSP 构建环境与待验证的应用运行时分别记录，避免只在 JDK 23 上运行而宣称 JVM 17 支持。
版本目录隔离 SNAPSHOT 和候选制品；不改变已有数据库结构、查询语义、连接所有权或业务项目。

## Delivery

2026-10-29 完成技术验收。实现提交 0d9c1e0 已推送 origin/master。

以下为该阶段的历史记录，测试总数和产物校验值对应当时的代码，包含后来移除的应用案例；当前代码需重新运行 [验收和打包](../../consuming.md#验收和打包)。

```sh
env JAVA_HOME=/path/to/jdk-23 ./gradlew \
  -PtoastyVersion=0.1.0-rc.1 \
  -Porg.gradle.java.installations.paths=/path/to/jdk-17 \
  verifyMilestone mavenBundle --console=plain
```

- JDK 23.0.1 / Temurin 17.0.21+9，各 201 项，失败/错误/跳过均为零；共 402 次执行，不重复计作新契约。
- 完整入口通过，包括 PostgreSQL/SQLite 契约、应用案例、KSP 增量测试、quickstart 与两种 Maven 消费方式。
- 产物：build/distributions/toasty-kt-0.1.0-rc.1-maven.zip，580349 字节。
- SHA-256：4adf1ffd4aafd282dbde13936c135342b0dc4057f7eb366ba15f9d3446f03192。
- 包完整性、七个坐标的 JAR/sources/POM/metadata、无 SNAPSHOT/test-fixtures、所有库 class 文件 Java 17 版本均核对通过。
- 自审覆盖任务依赖/测试复用、构建与应用 JVM 分离、发布依赖隔离及版本目录；无待修正问题。
- 原业务库保持只读；外部制品仓库未发布，业务试点和 MySQL 仍按路线图推进。
