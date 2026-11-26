# SQL 预览、观测与批量写入

## 纯预览

```kotlin
val query = Teams.where { Teams.code eq "dev" }.oneOrNull()
val preview = database.preview(query)
println(preview.text)
val parameterTypes = preview.parameterSets.single().map { it.type }
val team = query.runOn(database)
```

Database.preview 不连接数据库、不执行查询、不创建 JDBC PreparedStatement。
SQL 由实际后端的序列化生成，结果包含 text、parameterSets 和 resultColumns。
普通语句有一组参数，批次有多组；toString 仅展示参数类型，值通过 parameterSets 显式读取。
预览不是将值插回 SQL，也不是数据库实际 schema、SQL 语法或执行计划验证。

结构化 one/oneOrNull 预览执行时相同的两行探测限制；已有 limit 更小时保留原限制。
原生 SQL 与 RETURNING 保持原文。include 的子查询依赖读取父键，完整静态预览明确抛 UnsupportedFeature，
可预览父查询，再用执行观测检查实际子查询。空批次无 SQL 可预览。
自定义 Connector/Executor 没有实现预览时明确拒绝，不通过临时连接模拟预览。

## 可选执行观测

```kotlin
import toasty.runtime.observed

val observed = connector.observed { event ->
    println("${event.duration}: ${event.sql.text}")
    // event.failure 为 null 表示该驱动操作成功
}
val database = Database(schema, observed)
```

包装器复用原连接和事务，后端须实现纯 preview。每次实际 SQL/批处理完成报告一个 SqlEvent，
包含 SQL 描述、Duration 和失败，不保存结果行；事务控制和纯预览不产生 SQL 事件。
耗时覆盖驱动操作（包括参数绑定与缓冲结果），不包含领域 Mapping 构造。
语句成功事件不等于所在事务已经提交，后续操作仍可能触发回滚。

普通回调 Exception 不影响 SQL 结果；CancellationException 与 fatal error 继续传播。
已有数据库失败优先，回调失败附为 suppressed。默认没有日志输出，也不内插或打印绑定值。
回调同步调用，不应执行阻塞操作或在同一事务句柄内重入 SQL。

## 同 SQL 批量写入

```kotlin
val result = batch(teams) { team ->
    Teams.insert {
        it[code] = team.code
        it[name] = team.name
    }
}.runOn(database)

val updated = batch(teams) { team ->
    sql("UPDATE team SET name = ? WHERE code = ?")
        .bind(team.name).bind(team.code)
}.runOn(database)
```

batch 在构造阶段遍历输入、构造普通写入命令并编码值，没有 I/O。执行仍只有 runOn。
所有输入必须生成相同 SQL 和参数 scalar 形状；nullable 与非 nullable 参数可共享对应存储 scalar。
输入顺序也是结果顺序。空批次运行无 I/O，返回空 counts。
当前完整快照输入，调用方可自行分块；需要跨分块原子性时使用同一个显式事务。

驱动只 prepare 一次，每组参数 addBatch，最后 executeLargeBatch。
BatchResult.counts 的 Known(n) 表示该输入影响 n 行，Unknown 表示成功但驱动未报告行数；
Unknown 不等于零。没有伪造的总行数、自动生成键或返回实体映射。

独立批次使用一个连接和事务，全部成功才提交。已有事务内使用同一个 tx，不开启嵌套事务。
一旦驱动执行失败、取消或返回非法结果，事务标记 rollback-only；业务捕获异常后仍不能提交部分批次。
纯构造、预算或 SQL 形状验证失败尚未发生写入，不将已有事务标记失败。
连接关闭、回滚、取消及 suppressed 错误复用既有生命周期，不自动重试。

SQLite/PostgreSQL 支持 Table 普通 insert/update/delete 与原生 INSERT/UPDATE/DELETE，SQLite 另支持 REPLACE。
不支持批处理读取、RETURNING、WITH、混合 SQL 形状；不支持批写入的后端明确拒绝，不退化成循环单条执行。
每条语句遵守绑定预算，而不是把整个批次参数加起来当作一条语句。

可运行实例：[TodoDao.createAll](../examples/quickstart/src/main/kotlin/toasty/example/Dao.kt) 和
[quickstart](../examples/quickstart/src/main/kotlin/toasty/example/Main.kt)。

DataSource/池的生命周期、PG 原生类型及其事务失败规则见 [JDBC](jdbc.md)。
