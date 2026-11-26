# 显式批量关系读取

单层 hasMany/include 在统一 Query<R> 上返回 Related<P, C>。
关联是显式读取计划，领域对象不注入关系属性或加载状态。

```kotlin
val todos = from(Todos).select().where { done eq false }.orderBy { id.asc() }
val relation = hasMany(Users.id, todos, Todos.userId)

val query: Query<Related<User, Todo>> = from(Users).select()
    .where { enabled eq true }
    .orderBy { id.asc() }
    .limit(20)
    .include(relation)

val loaded = query.runOn(database)
val result = loaded.map { UserWithTodos(it.parent, it.children) }
```

先对父记录过滤、排序、分页，再按父键批量读取子记录并归组。
一批绑定预算内是两次 SELECT；超预算按父键分批，同时计入子投影、过滤和排序等实际固定参数。
父/子可选择不同的投影，关联键未选时在存储查询中显式补入，解码时只传所选布局。
空父结果跳过子查询；没有子记录返回空列表。

父键必须是非空主键或 unique 列；子键可 nullable，标量存储类型必须一致。
子查询不能带全局 limit/offset。include 结果是普通只读 Query，不能继续修改源 SQL 或写入。
父基数在调用父、子 mapper 前检查，结果 shape、字段归属和列宽继续严格验证。

多步读取在同一事务、同一连接完成；已有 Database 事务句柄会被复用。
任一子查询失败或取消时回滚并关闭连接，原始异常与 suppressed 清理错误保持。
领域对象构造或之后的内存转换需要回滚之前写入时，调用方应置于显式 transaction 块中。

```kotlin
database.transaction { tx ->
    val related = query.one().runOn(tx)
    val domain = assemble(related) // 失败同样导致回滚
}
```

不自动维护模型关系图、级联写入或属性访问 I/O。
复杂 JOIN、聚合、每父分页和嵌套统计继续使用 [直接 SQL](mapping.md)。

实际行为验证见 [RelationIntegrationTest](../toasty-model/src/test/kotlin/toasty/model/RelationIntegrationTest.kt)。

## DISTINCT 与 OFFSET

父查询可以独立 offset，或组合 limit；父页确定后才读取该页关联记录，one/oneOrNull 的探测保留 offset。
子查询不支持全局 limit/offset，包含 offset(0)；不能把一次全局跳过误当成每个父记录的分页。

DISTINCT 父查询必须显式选择父 key，DISTINCT 子查询必须显式选择 foreign key。
这些列可参与投影映射，即使领域返回值不需要暴露 key，也由调用方明确选出 SQL 需要的列。
普通未去重投影仍可自动补隐藏 key；去重投影不能补列后悄悄改变查询含义。
绑定预算按实际子投影、过滤和排序等固定参数扣除，DISTINCT 通过输出序号排序的表达式只绑定一次。
