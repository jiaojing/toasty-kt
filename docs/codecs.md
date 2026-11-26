# 值类型与 codec

Table、Mapping、SQL 参数和标量结果共用 ValueCodec<T>。Model 保持普通 Kotlin 类型，
没有全局 codec 注册，也不要求序列化注解。nullable 和领域值继续通过 nullable()/transform() 组合。

基础列用 long/string/boolean/int/double/bytes 简写，Field/Path 的 .nullable() 用于定义可空列；
ValueCodec.nullable() 仍可直接用于 SQL 参数、标量结果和显式列定义。完整声明规则见 [Table](table-api.md)。

## 定义字段时转换

Table、Columns 和 `mapping { … }` 都支持在定义阶段组合已有 codec。

```kotlin
val id = long("id", key = true, auto = true).transform(
    decode = ::AccountId,
    encode = AccountId::value,
)

val type = string("type").transform(
    decode = FlowType::valueOf,
    encode = FlowType::name,
)

val optionalCode = string("optional_code").transform(
    decode = ::Code,
    encode = Code::value,
).nullable()
```

transform 复用 ValueCodec.transform，参数语义相同：encode 将领域值转换为原 Kotlin 值，decode 反向转换。
它不改变列名、存储类型、数据库空性、顺序和 key/auto/unique；不会运行转换函数或访问数据库。
Table 得到 Path<Model, Domain>，可构造条件和赋值。具名结果布局得到对应作用域的 Field<S, Domain>。
enum、value class 和其他领域类型采用同一机制，底层 AST、Planner 和驱动只识别原有存储值。
比较、排序、DISTINCT 和聚合仍按存储表示执行，不按领域值的 Kotlin 顺序或 equals 执行。

定义修饰返回新句柄，应将链式结果保存在属性中；原句柄失效。
schema、完整 mapper 或字段投影冻结后禁止转换，不能改变已经捕获的查询与映射。
可以重复 transform 组合转换；每一步保持前一步的存储表示。

transform(...).nullable() 对 SQL NULL 绕过内部转换函数。
nullable().transform(...) 则显式转换 nullable 源值，decode 会收到 null，encode 可以返回 null。
这与 ValueCodec 的组合次序一致；transform 本身不从领域类型推断数据库是否可空。

字段公开只读 codec，可复用于原生 SQL 参数和结果：

```kotlin
sql("SELECT type FROM case_flows WHERE type = ?")
    .bind(FlowType.TRADE, FlowLogs.type.codec)
    .rows(FlowLogs.type.codec)
    .runOn(database)
```

Table.decode(row) 负责 Row → 完整 Model；字段 codec 负责存储值与单个领域值之间的转换。
自定义转换异常按原类型传播；自动提交后解码失败不撤销写入，需要整体回滚时使用显式事务。

## 存储表示

| Kotlin 类型 / codec | SQLite 存储 | 契约 |
| --- | --- | --- |
| LongCodec | INTEGER | Long 范围 |
| IntCodec | INTEGER | 解码检查 Int 范围，不截断 |
| DoubleCodec | REAL | 只接受有限数，不把 INTEGER/TEXT 结果宽松转为 Double |
| StringCodec | TEXT | 不做数值到字符串的自动转换 |
| BooleanCodec | INTEGER | 只接受 0/1 |
| BytesCodec / ByteArray | BLOB | 编码和解码复制，存储值按内容相等 |
| UUIDCodec | TEXT | UUID 标准字符串表示 |
| BigDecimalCodec | TEXT | 保留精度、scale 和指数表示 |
| InstantCodec | TEXT | ISO Instant，保留纳秒 |
| LocalDateCodec | TEXT | ISO 本地日期 |
| LocalDateTimeCodec | TEXT | ISO 本地日期时间，不引入时区 |
| TimestampCodec | TEXT | 经 Instant 保存时间点和纳秒，不依赖系统时区 |
| JsonCodec | TEXT + json_valid CHECK | JSON 传输文本，应用 serializer 负责对象转换；PG 使用原生 JSONB |

BigDecimal 的 TEXT 表示用于精确存取，不提供 SQLite 原生十进制运算或数值排序。
时间 TEXT 也不承诺跨不同小数位格式的字典序；需要数据库排序/范围运算时应按业务选择统一存储 codec。
已有表不会因增加 codec 自动迁移；同一存储列应持续使用同一约定。

```kotlin
object Orders : Table<Order>("orders") {
    val id = column("id", UUIDCodec, key = true)
    val amount = column("amount", BigDecimalCodec)
    val createdAt = column("created_at", InstantCodec)
    val attachment = column("attachment", BytesCodec.nullable())
    // override decode(row) ...
}

val amount = sql("SELECT ?")
    .bind(BigDecimal("1234567890.1234500"), BigDecimalCodec)
    .rows(BigDecimalCodec).one().runOn(database)
```

SQL.bind 提供 Long/String/Boolean/Int/Double/ByteArray 的便捷重载，其余值显式传入 codec。
nullable 参数也显式传 codec；这样 NULL 的存储类型确定。
非法存储类型、非法 NULL、整数越界及标准领域文本解析失败抛出 InvalidResult；非有限 Double 在编码时拒绝。
自定义 transform 的领域校验异常由调用方定义，继续按原语义传播。

PostgreSQL 的原生 uuid/numeric/日期时间使用显式 Native*Codec，见 [DataSource 与后端](jdbc.md#postgresql-原生类型)。
上述 TEXT codec 不因增加 PostgreSQL 而改变表示。原生类型须按目标数据库的精度/比较语义使用。

JSON 的 NULL、原生类型和 TEXT 兼容选择见 [JSON](json.md)。JsonCodec 不依赖或内置 JSON 解析器。
