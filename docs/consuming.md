# 独立工程消费与候选产物

候选版本为 0.1.0-rc.1，范围见 [支持矩阵](support.md)，阶段与停止线见 [路线图](roadmap.md)。
七个库模块都配置了 maven-publish，verification 仓库写入 build/maven/<version>，按版本隔离。
不写 mavenLocal，也不涉及外部仓库发布。

## 验收和打包

构建使用 JDK 23，最低应用运行时验证使用 JDK 17。两者可以不同；先安装这两个 JDK。
若 Gradle 已能自动发现 JDK 17，可省略 java.installations.paths 参数。

```sh
JAVA_HOME=/path/to/jdk-23 ./gradlew \
  -Porg.gradle.java.installations.paths=/path/to/jdk-17 \
  -PtoastyVersion=0.1.0-rc.1 \
  verifyMilestone mavenBundle
```

verifyMilestone 运行全部 check、复用相同测试类的 minimumRuntimeTest，以及 quickstart。
普通 test 使用构建 JDK；minimumRuntimeTest 明确选择 Java 17 launcher。
独立工程的 Gradle/KSP 仍使用构建 JDK，生成应用分别在测试指定的 Java 运行时执行，并断言实际版本。
Kotlin 的 -Xjdk-release=17 与 Java 的 --release 17 同时限制生产代码可见 API，避免仅降低字节码版本。

mavenBundle 依赖完整验收成功，生成：

```text
build/distributions/toasty-kt-0.1.0-rc.1-maven.zip
```

包内是标准文件 Maven 仓库，包含七个坐标的 JAR、sources、POM、Gradle metadata 及校验文件。
中间 verification 目录仍是构建输出；失败时以本次任务结果为准，不把遗留的旧包当作新交付。

只验证当前构建 JDK 的发布消费可运行：

```sh
./gradlew -PtoastyVersion=0.1.0-rc.1 :tests:consumer:test
```

## 独立应用使用

解压 Maven 包到应用可读的目录，将该目录加入应用仓库。第三方依赖继续从原有仓库获取。

```kotlin
repositories {
    maven {
        url = uri("/absolute/path/to/unpacked-toasty-repository")
        content { includeGroup("toasty") }
    }
    mavenCentral()
}

dependencies {
    implementation("toasty:toasty-model:0.1.0-rc.1")
    implementation("toasty:toasty-driver-postgres:0.1.0-rc.1")
    // SQLite 则选择 toasty-driver-sqlite。
    // 启用 KSP 时添加：ksp("toasty:toasty-ksp:0.1.0-rc.1")
}
```

应用提供自己的 DataSource、pgJDBC 和连接池配置；PostgreSQL 模块不会选择池或传递引入 pgJDBC。
SQLite 模块带 Xerial 驱动，也提供 Path 入口。JSON serializer 仍由应用选择。
DAO 接入见 [quickstart](../examples/quickstart/src/main/kotlin/toasty/example/Main.kt)、[JDBC](jdbc.md)；
KSP 插件与版本用法见 [KSP](ksp.md)。

## 消费验收覆盖

测试先发布七个库模块，再使用 Gradle TestKit 创建两个仓库外临时工程：

- 普通 Kotlin 工程仅通过 POM 解析，手写 Table 和条件。
- KSP 工程使用 Gradle metadata，按坐标引入处理器，生成普通 find/delete 扩展。

两个工程只声明前端和所选驱动，验证 core/runtime/jdbc 的传递依赖；不使用 project/includeBuild、直接 JAR 引用或 mavenLocal。
它们构建并运行 SQLite JSON/转换列 CRUD、主键/组合唯一键冲突、分页聚合、预览、RETURNING、事务和 SQL 映射。
PostgreSQL 真数据库行为由驱动测试与共享契约验证；独立工程另验证没有 pgJDBC 时仍能纯预览 SQL，不借连接。

正常 runtimeClasspath 不含 JUnit、test-fixtures、JSON serializer、HikariCP、pgJDBC、KotlinPoet 或 KSP API。
KotlinPoet/KSP API 属于处理器自己的依赖。testFixtures 在仓库内部共享契约，其 variants 不作为产品发布。
Kotlin/KSP 版本由本项目 catalog 固定传入临时工程。

本地 Maven 包是可移交产物，尚未上传 Maven Central 或内部仓库。
目标仓库地址、权限和不可变版本策略明确后，可在现有 publication 上接入发布，不改变应用 API。
