# 统一普通 DAO，移除 SQL 接口生成

## Feature

所有应用代码以普通 DAO 持有 Database，方法内组合 Table DSL 或参数化 SQL/Mapping，统一 runOn 执行。
移除 @Query → 接口 → Impl 的另一套组织路径，以及重复的 manual-table 示例。
KSP 仅为选中的 Table 列生成 find/delete 普通扩展，仍为可选构建工具。

## Design

- 删除 @Query、仅供 DTO 生成使用的 @Column、SQL 接口解析/生成、命名参数转换及其专属测试。
- 保留 sql().bind().rows(mapping)、默认 Table.decode、Query/Command 和显式事务，底层执行语义不变。
- quickstart 的 SQL 与 DTO 映射迁入普通 UserDao 和独立 Mapping，保留 JOIN/聚合的运行示例。
- 移除 manual-table 模块与构建接线，仅保留 quickstart 展示同一套 API。无 KSP 编译仍由现有 consumer 验证。
- 不保留旧接口别名或占位注解；旧 consumer 改用普通 DAO，SQL 参数显式 bind。

## Acceptance

- [x] 公共产物和处理器不再包含 @Query / @Column 与接口 Impl 生成代码，Table 列扩展仍能生成。
- [x] quickstart 通过普通 DAO 完成 Table CRUD、参数化 SQL、DTO 映射与 JOIN 聚合，并复用同一事务句柄。
- [x] Table 辅助扩展的真实编译、诊断、增量和无 KSP 验证通过；原生 SQL 与事务契约保持。
- [x] manual-table 模块已移除，当前文档与迁移说明一致，构建和 quickstart 运行通过。

## Tasks

- [x] 移除生成路径，迁移 DAO/Mapping 示例与相关测试，清理重复示例和文档。
- [x] 完成验证和审查，按既有授权提交推送。

实现：done @ `2b074b9`，已推送至 `origin/master`。

## Verification

2026-10-29，JDK 23：

```sh
env JAVA_HOME=/path/to/jdk-23 \
  ./gradlew clean build :examples:quickstart:run --console=plain
```

通过，全库 64 个测试，零失败、零错误、零跳过。受影响的 model/KSP/quickstart 测试实际执行，
未变化的 core/runtime/SQLite 测试复用构建缓存。Main 最后调整统计结果只执行一次后，单独运行 quickstart 再次通过。

- KSP 保留 4 个真实 consumer 功能测试，覆盖 18 类公共 API 误用、12 类列标记诊断，
  自定义列类型/nullable、名称冲突、标记切换/移除/恢复、源删除、类型延期及无 KSP 编译。
  移除的 3 个功能测试及 2 个词法测试只属于已删除的 SQL 接口生成路径，不再保留对应约束。
- quickstart 的 2 个接口生成测试改为普通 DAO 用例：显式 DTO 映射、LEFT JOIN 聚合含零子记录、
  SQL-only 读取无需注册 Table，以及 Table 写入与 SQL 读取共用事务、回滚、提交和父/过期句柄拒绝。
  原有生成列扩展/DAO 集成测试保持。
- 原生 SQL 7 项、Table 11 项、关系 9 项及底层运行时/驱动契约验证通过，未改写执行、参数绑定或连接所有权。
- 检查重建 JAR：toasty.sql.Query、toasty.model.Column 和删除的 SQL 生成/解析类均不存在。
  quickstart 的 KSP 输出只有 UsersHelpers.kt / TodosHelpers.kt；manual-table 目录和 Gradle include 已移除。
- 当前 README/设计/用法/迁移文档的本地链接检查、git diff --check 通过；历史交付记录保留当时事实。

审查：删除仅供接口生成使用的符号、SQL 转换和 CR 字面量适配，没有留空注解或代理替代层。
DAO、DTO 和 Mapping 均为普通 Kotlin 声明，继续使用现有 sql/Query/Database；KSP 剩余延期逻辑迁入共享符号工具。
这是实验性 API 的源代码变更，旧 consumer 需改写并重编译；存储 schema 与数据协议不变。
用户已有的 Tables.kt 排版修改保持原样，不纳入本次提交。
