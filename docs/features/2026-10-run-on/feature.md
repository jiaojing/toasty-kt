# 统一 runOn 与列级辅助函数标记

## Feature

执行统一为 runOn(database) / Database.run。结果基数在构造阶段选择，与执行环境和 SQL limit 分开。
KSP 辅助函数继续标注在列属性上，使用 @FindBy / @DeleteBy 精确选择生成内容，移除含义偏查询的 @Lookup。

## Design

- Query<T> 仍表示行类型为 T 的查询，默认执行结果为 List<T>，也是 Command<List<T>>。
- one() / oneOrNull() 仅构造 Command<T> / Command<T?>，没有 I/O；基数先于解码验证。
- 所有 Command<R> 共用 runOn(database): R，Database.run 为唯一执行入口。写入仍返回行数，RETURNING 默认列表。
- limit 是 SQL 行数限制；one 是结果基数约定，不以 limit(1) 掩盖多行。结构化 SELECT 可探测两行，
  原生 SQL 和 RETURNING 保持原语句、只执行一次。不存在 listOn/oneOn/executeOn 或 fetch* 镜像入口。
- @FindBy / @DeleteBy 的目标为 Kotlin PROPERTY，标在 Table 的 val 列上，可单独或同时使用。
  生成同包普通扩展，复用公共 DSL，不持有数据库。没有 Table 级 @GenerateHelpers 配置。
- SQL DAO 生成器按返回形状构造相同的基数命令并 runOn；Model、codec、连接和事务规则保持。

## Acceptance

- [x] 查询构造、one/oneOrNull 不获取连接；默认列表、必需单行、可选单行与写入均通过 runOn 执行。
- [x] limit 与基数独立，多行错误先于 DTO 构造，NULL、SQL/RETURNING 单次执行及事务回滚规则保持。
- [x] 单独 @FindBy / @DeleteBy 只生成所选函数，同时标注生成两种；缺失/错误类型及名称冲突有真实编译验证。
- [x] 删除或修改标记的增量输出正确，无 KSP 的 Table 继续独立使用，SQL DAO、两个示例和完整 build 通过。
- [x] 迁移现有文档和 consumer，记录旧执行入口与 @Lookup 的替换方式。

## Tasks

- [x] 收敛执行契约与 KSP 标记，迁移 consumer 和测试。
- [x] 验证并更新文档，审查后按已有授权提交推送。

实现：done @ `aaa59e6`，已推送至 `origin/master`。

## Verification

2026-10-29，JDK 23：

```sh
env JAVA_HOME=/path/to/jdk-23 \
  ./gradlew build :examples:quickstart:run :examples:manual-table:run --console=plain
```

通过，全库 69 个测试，零失败、零错误、零跳过。受影响的测试实际执行，未变化的模块复用 up-to-date 结果。
两个 SQLite 示例运行通过，manual-table 不启用 KSP。

- Table/SQL/关系用例迁移到统一 runOn，验证构造无 I/O、默认列表、单行/可选单行、
  limit 与基数独立、基数先于领域构造、nullable、RETURNING 单次执行及事务回滚和取消。
- KSP 的 7 个 consumer 功能测试和 2 个词法测试通过。真实编译验证 18 类公共 API 误用、
  12 类 Table 标记诊断和 26 类 SQL DAO 诊断；只标 find/delete 时，另一方法不存在。
- 增量验证同时标注 → 仅 find → 仅 delete → 移除标记 → 恢复标记，以及源删除和未解析类型延期。
  DTO 映射、名称转义、独立文件依赖和 SQL DAO 的终结扩展别名继续验证。

审查：Query<T> 与写入共用 Command<R> 的运行路径，one/oneOrNull 只封装基数要求，执行时先检查再解码。
结构化 SELECT 仍最多探测两行，原生 SQL/RETURNING 不改写；没有新连接 owner 或重复执行。
KSP 按属性合并两类标记，仅为选中操作检查冲突并生成普通扩展，不解析初始化函数体或注入成员。
不新增测试方法，仅扩充相关行为与编译用例。core/runtime/driver 和工具链无变更。

迁移：旧 …On/fetch* 和 @Lookup 已移除，当前 consumer 全部迁移；具体替换见
[模型 API 迁移](../../model-api.md)。数据 schema 不变。
