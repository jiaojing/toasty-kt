# 单表聚合与计算表达式

## Feature

把常见的单表统计和原子更新纳入现有 Query/Command；DAO 仍只持有 Database。
实现 COUNT/MIN/MAX、GROUP BY/HAVING、列间比较、加减乘投影及表达式更新。
Spring 事务适配继续搁置，复杂关联、CTE、窗口查询继续使用参数化 SQL。

## Design

- 列与计算结果共享 Expression<M,T>，复用 Projection/RowMapper/Row 和 runOn。
  Field 继续表达结果字段；Mapping 的字段不因此获得物理列或 SQL 表达式能力。
- 存储 AST 区分表达式与 SELECT 输出项；别名只修饰输出，不改写 WHERE/HAVING 的求值对象。
  普通赋值与表达式赋值共享 Assignment；字面量继续按目标列类型绑定，保留 typed NULL。
- COUNT(*) 与 COUNT(column) 区分，结果为非空 Long；MIN/MAX 使用源 codec 的可空版本。
  不复制 SUM/AVG 的同类型返回假设；本轮不提供 SUM/AVG/除法，先明确各数据库的扩宽、空值和精度规则。
- 加减乘只对 Kotlin Number/Number? 开放，要求相同的数值存储类型，保留左侧领域 codec；NULL 传播，禁止把可空表达式写入非空列。
  运算/排序遵循实际存储表示；文本表示的 decimal 不当作数值执行。
- GROUP BY 首期只接收物理列，计算分组键走原生 SQL，避免重复绑定参数在 PostgreSQL 中不再被视为相同表达式。
  分组查询检查非聚合列是否被分组，禁止 WHERE/SET 中聚合、嵌套聚合、跨表和 INSERT VALUES 引用源列。
  include 不能隐式给聚合查询补 key，明确拒绝分组父/子查询。
- 核心 SELECT 改为表达式输出项；物理 ColumnId 构造便利入口保留。调用 copy 的底层消费者改用 projection。
  mutation RETURNING 本轮仍使用物理列。

## Local references

本轮读取以下本地实现，仅借鉴结构和语义，不引入库依赖或复制实现。
参考版本分别为 Ktorm（HEAD `1f0fd021`）、Exposed（HEAD `09f814c61`）、Rust Toasty（HEAD `41f569a81`）：

- Ktorm `ktorm-core/src/main/kotlin/org/ktorm/schema/Column.kt` 的 ColumnDeclaring、`expression/SqlExpressions.kt` 的
  ColumnDeclaringExpression/AggregateExpression/ColumnAssignmentExpression：统一列与表达式，别名作为外层声明。
  `dsl/Aggregation.kt` 和 `dsl/QueryRowSet.kt`：其 count 使用 Int，读行统一返回可空值；我们采用更精确的逐表达式空性。
- Exposed `exposed-core/src/main/kotlin/org/jetbrains/exposed/v1/core/Function.kt` 的 Count/Min/Max：Long 计数、可空极值；
  `Alias.kt`、`statements/UpdateBuilder.kt`：别名包装与表达式赋值。
- Rust toasty `crates/toasty/src/stmt/query.rs` 的 count/project、`stmt/assignment.rs` 的 add/subtract：
  统计替换投影，相对更新在数据库完成；我们保留显式 one()/runOn() 的统一执行边界。

## Acceptance

- [x] 两驱动验证空集、全 NULL、计数、分组/HAVING、别名 DTO 和严格 cardinality。
- [x] 计算投影、列间比较和原子表达式更新通过 SQLite/PostgreSQL；NULL 和 codec 保持。
- [x] 非法分组/聚合/类型/跨表和参数预算在 I/O 前失败，include 与批写入不回退。
- [x] 应用统计改用同一查询 API，与原始 SQL 对照结果一致。
- [x] 独立消费、KSP、全量 build 和 quickstart 通过；文档及审查完成。
- [x] 按既有授权 commit/push，回写交付 SHA。

## Verification

以下为该阶段的历史记录，测试总数包含后来移除的应用案例；当前验收命令见 [消费文档](../../consuming.md)。

- JDK 23 下 `./gradlew build :examples:quickstart:run --console=plain` 通过，
  覆盖全模块、真实 PostgreSQL、SQLite、KSP 增量、两个独立 Maven 消费者与 quickstart。
- 补充原生 numeric/日期/时间聚合、Int 解码范围与原 SQL 对照后，相关模块测试通过。
  最终公共 API 收敛后再次完整构建通过，共 145 项测试，0 failure/error/skipped。
- 新增 7 项测试方法（两驱动共享契约各 2 项、runtime 2 项、include 1 项），其余在既有测试补断言。
  用真实 SQL 验证空集/全 NULL、严格基数、重复表达式参数顺序、NULL 传播、原子更新、batch 和事务回滚。
- DSL 聚合与原生 SQL 共用同一份 RowMapper，统计结果使用显式 Mapping 对照。
  原生 DECIMAL、Instant/Date/DateTime/Timestamp 和 Int/TEXT decimal codec 通过既有严格解码路径。

## Review

- 对照本地三项目后采用统一表达式、独立别名声明、Long 计数和可空极值；
  保持纯 Query 和显式 runOn，不引入 Query 与数据库的提前绑定或集合式查询终结。
- 结果列类型由 core 根据 schema/AST 推导；model、runtime 和 JDBC 共用这个结果元数据入口。
  表达式遍历和类型推导 helper 保持 internal，不导出仅供实现使用的工具。
- 检查 WHERE/SET/INSERT、分组与聚合层级、空性、批写入 SQL 形状、include 隐藏 key、
  参数预算与序列化顺序；保留 typed NULL 赋值，不把 nullable 算术结果写入非空列。
- alias 只修改 SELECT 输出，HAVING/ORDER BY 继续使用原表达式；标识符由方言引用。
  列捕获冻结规则扩展到 alias/聚合/算术，防止旧 nullable 句柄渗入表达式。
- 无新依赖，Spring/复杂 JOIN/窗口/SUM/AVG/除法不在此次交付。底层 AST 的源码迁移已写入 model-api。

- 最终 `git diff --check` 和本轮修改文档的本地链接检查通过；没有新增依赖或生成文件入库。

## Delivery

- 实现提交：`0bfeee0`，已推送至 origin/master。
- 交付记录随后提交；工作树无未交付代码。
