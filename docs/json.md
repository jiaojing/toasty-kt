# JSON 存储与应用 codec

JsonCodec 声明 JSON 存储，接收和返回 JSON 文本。它与 StringCodec 的普通 TEXT 表示明确分开。
应用使用 transform 接入序列化库，不需要在模型上添加 ORM 注解：

以下是使用 kotlinx.serialization 内建集合 serializer 的完整接线；应用自行添加
`org.jetbrains.kotlinx:kotlinx-serialization-json` 依赖。内建集合 serializer 无需序列化编译插件。

```kotlin
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import toasty.model.*

val json = Json
val serializer = MapSerializer(String.serializer(), String.serializer())
val settingsCodec = JsonCodec.transform<Map<String, String>>(
    encode = { value -> json.encodeToString(serializer, value) },
    decode = { text -> json.decodeFromString(serializer, text) },
)

data class Preference(val id: Long, val settings: Map<String, String>, val optional: Map<String, String>?)

object Preferences : Table<Preference>("preferences") {
    val id = long("id")
    val settings = column("settings", settingsCodec)
    val optional = column("optional_settings", settingsCodec).nullable()
    override val primaryKey = PrimaryKey(id)
    override fun decode(row: Row<Preference>) = Preference(row[id], row[settings], row[optional])
}
```

列表同样可使用 `ListSerializer(String.serializer())`，将结果类型改为 `List<String>`。
core/model 不依赖 JSON 库，JsonCodec 本身不解析文本；语法由应用 serializer 或数据库校验。
JsonCodec.transform 与其他 codec 共用 Table、Mapping、SQL 参数、RETURNING 和 batch 路径。

## 后端表示

| 后端 | 建表与绑定 | 读取 |
| --- | --- | --- |
| PostgreSQL | 默认 JSONB；pgJDBC PGobject 明确绑定 jsonb 类型，NULL 也带类型 | 接受原生 json/jsonb，拒绝 TEXT 和其他类型 |
| SQLite | TEXT + CHECK(json_valid(column))，保留 SQL NULL | 读取 JSON 文本；SQLite 没有独立 JSON 存储类 |

PostgreSQL 适配器对 pgJDBC 采用 compileOnly，运行时驱动版本由应用数据源提供，公共 API 不暴露 PGobject。
jsonb 的格式、键顺序、重复键和数字表示由数据库规范化，不承诺原始文本逐字往返。
已有 PostgreSQL json 列也可读取/写入；默认 DDL 选择不等同于自动迁移已有列。

SQLite 对 createSchema 创建的 JSON 列检查 JSON 合法性；外部建表需要应用自行配置相同约束。
任意 SQL 的 TEXT 输出不携带可区分的 JSON 类型信息，SQLite 驱动不会额外解析 JSON。
例如 SELECT 'not JSON' 配合低层 JsonCodec 会返回文本；使用应用 serializer 解码可校验内容，
需要数据库校验的 SQL 可显式调用 json(?)。SQLite 的 JSONB BLOB 不属于本次存储协议。

## SQL NULL 与 JSON null

| 存储值 | core 值 | JsonCodec.nullable() 读取 |
| --- | --- | --- |
| SQL NULL | Value.Null | Kotlin null |
| JSON null | Value.Json("null") | 字符串 "null" |
| JSON 字符串 "null" | Value.Json("\"null\"") | 带 JSON 引号的文本 |

应用 serializer 若把 JSON null 解码成 Kotlin null，再叠加 nullable()，可能合并两种 null。
需要保留区别时可以选择 JsonElement（JSON null 为 JsonNull 对象）或明确的领域类型。
JSON null 不满足 SQL IS NULL；JSON 列仍支持 isNull/isNotNull 及 eq(null)/neq(null)。

## 原生 SQL 与普通 TEXT

```kotlin
sql("SELECT settings FROM preferences WHERE id = ?")
    .bind(id).rows(settingsCodec).one().runOn(database)

sql("SELECT settings @> ? FROM preferences WHERE id = ?") // PostgreSQL
    .bind(filter, settingsCodec).bind(id).rows(BooleanCodec).one().runOn(database)
```

JSON 比较、包含、提取、索引等采用目标后端的参数化 SQL。通用 DSL 的 JSON equality、范围比较和非空 IN
在连接前拒绝，避免 PostgreSQL json/jsonb 和 SQLite 文本比较产生不同含义。

需要保持原有 TEXT 存储时，以 `StringCodec.transform` 接入同一组 encode/decode 函数。
旧字段不会因为新增 JsonCodec 自动改变表示。
改用 JSON codec 时，应用应安排已有数据合法性检查及 schema/数据迁移。
数据库语法失败按后端错误分类；领域解码异常继续由应用 codec 定义。PG 事务语句失败后仍须回滚。

依据：[PostgreSQL JSON 类型](https://www.postgresql.org/docs/18/datatype-json.html)、
[SQLite JSON](https://www.sqlite.org/json1.html)、
[pgJDBC PGobject](https://jdbc.postgresql.org/documentation/publicapi/org/postgresql/util/PGobject.html)。
