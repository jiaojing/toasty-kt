# 独立的结果列布局 Columns

## Feature

结果行由 SQL 的输出列名、值类型和 codec 描述，不必对应某张物理表。
引入 Columns，Table 在其基础上增加物理存储映射与约束；两者共用 Row、RowMapper 和 codec。
无需虚构表名，不增加独立的 SqlColumn / SqlMapper 系统。

### Scope

本轮实现 Columns、共享的类型化字段/结果布局，并保证现有单表与 KSP API 继续工作。
直接 SQL、参数绑定和 @Query 仍为后续交付，本轮不提供尚未执行的 sql()/rows() 空接口。

## Design

- Columns<Self> 不持有 TableId，不实现 SchemaSource，只声明结果列名与 codec。
- Field<S, T> 是类型化的结果字段；物理 Path<S, T> 增加 ColumnId 和 SQL 表达式能力。
  采用 Field 名称以保留已有 @Column 注解的命名与源码兼容。
- Projection 持有逻辑字段布局；只有进入单表 Statement 时才提取物理 ColumnId。
- Table<Self> 继承 Columns<Self>，原有 key/auto/unique 语法和冻结时机保留。
- Row 按已声明字段读取，RowMapper 同时支持结果字段与物理路径；映射层不构造假 ColumnId。
- Columns.mapper { ... } 使用全部声明列，rowMapper(...) 可以显式选择子集。
- 同一布局内名称唯一、非空且不含 NUL；首次构造完整 mapper 后冻结。
  同一个 Columns 类的不同实例也具有不同字段作用域，不能混用。
- 表字段保留过滤、排序和赋值；独立结果字段只用于结果读取，不具备持久化操作。

## Acceptance

- [x] 无需物理表名即可声明别名、nullable 和领域值 codec，并构造任意 DTO 的 mapper。
- [x] 读取未声明字段、混用不同实例作用域、列名重复/非法、冻结后添加列明确失败。
- [x] 真实外部 consumer 编译 Columns 与 Table 共用 Row/mapper；错误作用域、SchemaSource 注册与结果字段写入编译失败。
- [x] Table 原有 schema、约束、投影、RETURNING、关系加载和生成模型继续通过真实 SQLite 回归。
- [x] 更新 Columns 文档和整体设计，明确直接 SQL 尚未实现。

## Tasks

- [x] 实现 Columns 与共享字段/行布局，收敛物理 ColumnId 转换边界。
- [x] 补充列布局行为测试、外部 consumer 编译与已有 Table 集成验证。
- [x] 审查兼容性和冻结边界，验证后按已有授权 commit + push。

实现：done @ `66394b4`，已推送至 `origin/master`。

## Verification

2026-10-28，JDK 23：

```sh
env JAVA_HOME=/path/to/jdk-23 \
  ./gradlew build :examples:quickstart:run :examples:manual-table:run --console=plain
```

通过，全库 61 个测试，零失败、零跳过；受影响测试实际执行。
新增 4 个 Columns 行为测试，已有 Table 集成用例补充继承布局的真实 SELECT 与完整 mapper 冻结检查。
KSP 仍为 6 个功能测试，预期编译失败场景从 46 个增加至 54 个；无 KSP consumer 验证结果字段的能力边界，
生成器名称冲突测试新增名为 Field 和 Columns 的模型。两个 SQLite consumer 运行通过。

审查确认 Columns 无 TableId 或 SchemaSource；Path 保留物理能力，存储 AST 仅接收真实物理列。
行读取以声明的字段句柄定位，不按相同名称猜测 codec；映射列名重复明确拒绝。
Table 原有声明语法和约束保持，mapper 会同时冻结物理定义与共享布局。
Row / rowMapper 的 JVM 参数签名扩展至 Field，实验性版本 consumer 需重新编译。
Operation、runtime 和驱动没有变化，直接 SQL / @Query 尚未作为本轮已支持能力。
