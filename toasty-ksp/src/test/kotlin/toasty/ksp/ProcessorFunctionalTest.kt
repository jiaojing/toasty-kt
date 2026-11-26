package toasty.ksp

import java.io.File
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.*

class ProcessorFunctionalTest {
    @Rule @JvmField val temporary = TemporaryFolder()
    private val imports = "package fixture\nimport toasty.model.*\n"
    private val user = imports + """
        data class User(val id: Long, val name: String, val email: String?, val enabled: Boolean)
        object Users : Table<User>("users") {
            @FindBy @DeleteBy val id = long("id", key = true, auto = true)
            @FindBy val name = string("name")
            @FindBy @DeleteBy val email = string("email").nullable()
            @DeleteBy val enabled = boolean("enabled")
            override fun decode(row: Row<User>) = User(row[id], row[name], row[email], row[enabled])
        }
    """.trimIndent()
    private val todo = imports + """
        data class Todo(val id: Long, val title: String, val userId: Long)
        object Todos : Table<Todo>("todos") {
            @FindBy @DeleteBy val id = long("id", key = true)
            val title = string("title")
            val userId = long("user_id")
            override fun decode(row: Row<Todo>) = Todo(row[id], row[title], row[userId])
        }
    """.trimIndent()

    private inner class Fixture(
        models: Map<String, String> = mapOf("User.kt" to user, "Todo.kt" to todo),
        withKsp: Boolean = true,
    ) {
        val directory: File = temporary.newFolder()
        private val root = File(System.getProperty("toasty.root"))
        init {
            File(directory, "settings.gradle.kts").writeText("""
                pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
                rootProject.name = "processor-consumer"
            """.trimIndent())
            fun jar(module: String) = File(System.getProperty("toasty.jar.$module")).invariantSeparatorsPath
            val runtime = listOf("toasty-core", "toasty-runtime", "toasty-model").joinToString { "\"${jar(it)}\"" }
            val plugin = if (withKsp) "id(\"com.google.devtools.ksp\") version \"${System.getProperty("toasty.ksp.version")}\"" else ""
            val processorFiles = (listOf(jar("toasty-ksp")) + System.getProperty("toasty.processor.classpath")
                .split(File.pathSeparator).map { File(it).invariantSeparatorsPath }).distinct().joinToString { "\"$it\"" }
            val processor = if (withKsp) "ksp(files($processorFiles))" else ""
            File(directory, "build.gradle.kts").writeText("""
                plugins {
                    kotlin("jvm") version "${System.getProperty("toasty.kotlin.version")}"
                    $plugin
                }
                repositories { mavenCentral() }
                dependencies {
                    implementation(files($runtime))
                    $processor
                }
                kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
                java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
            """.trimIndent())
            File(directory, "gradle.properties").writeText("org.gradle.jvmargs=-Xmx512m\nksp.incremental=true\n")
            models.forEach { (name, content) -> source(name, content) }
        }

        fun source(name: String, content: String): File = File(directory, "src/main/kotlin/fixture/$name").also {
            it.parentFile.mkdirs()
            it.writeText(content)
        }

        fun generated(name: String) = File(directory, "build/generated/ksp/main/kotlin/fixture/$name.kt")

        fun build(fail: Boolean = false): BuildResult {
            val runner = GradleRunner.create()
                .withProjectDir(directory)
                .withGradleInstallation(File(System.getProperty("toasty.gradle.home")))
                .withTestKitDir(File(root, "toasty-ksp/build/testkit"))
                .withEnvironment(System.getenv() + ("JAVA_HOME" to System.getProperty("toasty.build.java.home")))
                .withArguments(
                    "compileKotlin", "--console=plain", "--stacktrace", "--max-workers=2",
                    "--gradle-user-home", System.getProperty("toasty.gradle.user.home"),
                )
            return if (fail) runner.buildAndFail() else runner.build()
        }
    }


    @Test(timeout = 240_000)
    fun `helpers use the transformed domain type for keys enums and nullable columns`() {
        val fixture = Fixture(mapOf("Converted.kt" to imports + """
            @JvmInline value class UserKey(val value: Long)
            @JvmInline value class Handle(val value: String)
            enum class Phase { ACTIVE, PAUSED }
            data class ConvertedUser(val id: UserKey, val handle: Handle, val phase: Phase, val alias: Handle?)
            object ConvertedUsers : Table<ConvertedUser>("converted_users") {
                @FindBy @DeleteBy
                val id = long("id", auto = true).transform(encode = UserKey::value, decode = ::UserKey)
                @FindBy @DeleteBy
                val handle = string("handle").unique().transform(encode = Handle::value, decode = ::Handle)
                @FindBy
                val phase = string("phase").transform(encode = Phase::name, decode = Phase::valueOf)
                @FindBy
                val alias = string("alias").transform(encode = Handle::value, decode = ::Handle).nullable()
                override val primaryKey = PrimaryKey(id)
                init { unique(handle, phase) }
                override fun decode(row: Row<ConvertedUser>) = ConvertedUser(row[id], row[handle], row[phase], row[alias])
            }
        """.trimIndent()))
        fixture.source("Usage.kt", """
            package client
            import fixture.*
            import toasty.model.*
            fun read(): Query<ConvertedUser> = ConvertedUsers.findById(UserKey(1))
            fun handle(): Query<ConvertedUser> = ConvertedUsers.findByHandle(Handle("dev"))
            fun phase(): Query<ConvertedUser> = ConvertedUsers.findByPhase(Phase.ACTIVE)
            fun optional(): Query<ConvertedUser> = ConvertedUsers.findByAlias(null)
            fun remove(): Command<Long> = ConvertedUsers.deleteById(UserKey(1))
            fun insert() = ConvertedUsers.insert {
                it[handle] = Handle("dev"); it[phase] = Phase.ACTIVE; it[alias] = null
            }.onConflict(ConvertedUsers.handle).doUpdate { it[ConvertedUsers.phase] = incoming(ConvertedUsers.phase) }
            fun composite(): Command<Long> = ConvertedUsers.insert { }
                .onConflict(ConvertedUsers.handle, ConvertedUsers.phase).doNothing()
        """.trimIndent())
        assertEquals(TaskOutcome.SUCCESS, fixture.build().task(":compileKotlin")?.outcome)
        for (usage in listOf(
            "fun invalid() = ConvertedUsers.findById(1L)",
            "fun invalid() = ConvertedUsers.where { handle eq \"dev\" }",
            "fun invalid() = ConvertedUsers.insert { it[handle] = \"dev\" }",
        )) {
            fixture.source("Usage.kt", "package fixture\nimport toasty.model.*\n$usage\n")
            val result = fixture.build(fail = true)
            assertEquals(TaskOutcome.FAILED, result.task(":compileKotlin")?.outcome, result.output)
        }
    }

    @Test(timeout = 240_000)
    fun `table helpers share Query and Command contracts and invalid DSL combinations do not compile`() {
        val fixture = Fixture()
        fixture.source("Usage.kt", """
            package client
            import fixture.*
            import toasty.Database
            import toasty.model.*
            fun read(): Query<User> = Users.findById(1L)
            fun nullable(): Query<User> = Users.findByEmail(null)
            fun list(): Command<List<User>> = Users.findById(1L)
            fun required(): Command<User> = Users.findById(1L).one()
            fun optional(): Command<User?> = Users.findById(1L).oneOrNull()
            fun name(): Query<User> = Users.findByName("Alice")
            fun inactive(): Command<Long> = Users.deleteByEnabled(false)
            fun remove(): Command<Long> = Users.deleteById(1L)
            fun deleted(): Query<User> = Users.deleteById(1L).returning()
            fun changed(): Query<String> = Users.where { id eq 1L }.update { it[name] = "changed" }.returning(Users.name)
            fun construct() = from(Users).select { name }.where { enabled eq true }.distinct().orderBy { name.asc() }.offset(2).limit(10)
            suspend fun dao(database: Database) = Users.findById(1L).oneOrNull().runOn(database)
            fun insert() = insertInto(Users) { it[name] = "Alice"; it[email] = null; it[enabled] = true }
            fun skip(): Command<Long> = insert().onConflict(Users.email).doNothing()
            fun upsert(): Command<User> = insert().onConflict(Users.email).doUpdate {
                it[Users.name] = incoming(Users.name)
            }.returning().one()
        """.trimIndent())
        assertEquals(TaskOutcome.SUCCESS, fixture.build().task(":compileKotlin")?.outcome)
        val generated = fixture.generated("UsersHelpers").readText()
        assertTrue("fun Users.findById" in generated && "fun Users.deleteById" in generated)
        assertFalse("Executor" in generated || "Database" in generated)
        assertTrue("fun Users.findByName" in generated && "fun Users.deleteByEnabled" in generated)
        assertFalse("fun Users.deleteByName" in generated || "fun Users.findByEnabled" in generated)
        for (usage in listOf(
            "fun invalid() = Users.findById(123.toInt())",
            "fun invalid() = Users.findByEmail(false)",
            "fun invalid() = from(Users).where { name eq 123 }",
            "fun invalid() = from(Users).where { Todos.title eq \"x\" }",
            "fun invalid() = Users.where { id eq 1L }.update { it[name] = false }",
            "fun invalid() = Users.where { id eq 1L }.update { it[Todos.title] = \"x\" }",
            "fun invalid() = from(Users).select { name }.delete()",
            "fun invalid() = from(Users).update { it[name] = \"x\" }",
            "fun invalid() = from(Users).delete()",
            "fun invalid() = Users.where { id eq 1L }.limit(1).delete()",
            "fun invalid() = Users.where { id eq 1L }.update { it[name] = \"x\" }.where { Users.id eq 2L }",
            "fun invalid() = Users.where { id eq 1L }.delete().where { Users.id eq 2L }",
            "fun invalid() = from(Users).select { name }.update { }",
            "fun invalid() = Users.findById(1L).map { it.name }",
            "fun invalid() = Users.findById(1L).all()",
            "fun invalid() = Users.findById(1L).database",
            "fun invalid() { for (u in Users.findById(1L)) println(u) }",
            "fun invalid() = toasty.sql.sql(\"SELECT 1\").rows(LongCodec).where { Users.id eq 1L }",
            "fun invalid() = Users.create()",
            "fun invalid(): Command<User> = Users.findById(1L)",
            "fun invalid() = Users.findById(1L).one().where { Users.enabled eq true }",
            "fun invalid() = Users.deleteByName(\"Alice\")",
            "fun invalid() = Users.findByEnabled(true)",
            "fun invalid(): Command<Long> = Users.insert { }.onConflict(Users.id)",
            "fun invalid() = Users.insert { }.onConflict(Todos.title)",
            "fun invalid() = Users.insert { }.onConflict(Users.id).doUpdate { it[Users.name] = incoming(Users.enabled) }",
            "fun invalid() = Users.insert { }.onConflict(Users.id).doUpdate { it[Users.name] = incoming(Todos.title) }",
        )) {
            fixture.source("Usage.kt", "package fixture\nimport toasty.model.*\n$usage\n")
            val result = fixture.build(fail = true)
            assertEquals(TaskOutcome.FAILED, result.task(":compileKotlin")?.outcome, result.output)
        }
        val manual = Fixture(withKsp = false)
        assertEquals(TaskOutcome.SUCCESS, manual.build().task(":compileKotlin")?.outcome)
    }

    @Test(timeout = 240_000)
    fun `invalid lookup owners columns and generated names have source diagnostics`() {
        val fixture = Fixture(emptyMap())
        val dto = "data class Item(val id: Long)\n"
        val invalid = listOf(
            "@FindBy @DeleteBy val id: Long = 1L" to "table column",
            "class Items : Table<Item>(\"items\") { @FindBy @DeleteBy val id = long(\"id\"); override fun decode(row: Row<Item>) = Item(row[id]) }" to "top-level Table object",
            "object Outer { object Items : Table<Item>(\"items\") { @FindBy @DeleteBy val id = long(\"id\"); override fun decode(row: Row<Item>) = Item(row[id]) } }" to "top-level Table object",
            "private object Items : Table<Item>(\"items\") { @FindBy @DeleteBy val id = long(\"id\"); override fun decode(row: Row<Item>) = Item(row[id]) }" to "public or internal",
            "object Items { @FindBy @DeleteBy val id = 1L }" to "extend Table",
            "object Items : Table<Item>(\"items\") { @FindBy @DeleteBy val id = 1L; override fun decode(row: Row<Item>) = Item(1) }" to "typed Path",
            "object Items : Table<Item>(\"items\") { @FindBy @DeleteBy private val id = long(\"id\"); override fun decode(row: Row<Item>) = Item(row[id]) }" to "accessible val",
            "object Items : Table<Item>(\"items\") { @FindBy @DeleteBy var id = long(\"id\"); override fun decode(row: Row<Item>) = Item(row[id]) }" to "accessible val",
            "object Items : Table<Item>(\"items\") { @FindBy @DeleteBy val id = long(\"id\"); @FindBy @DeleteBy val Id = long(\"second\"); override fun decode(row: Row<Item>) = Item(row[id]) }" to "helper names collide",
            "object Items : Table<Item>(\"items\") { @FindBy @DeleteBy val id = long(\"id\"); fun findById(value: Long) = value; override fun decode(row: Row<Item>) = Item(row[id]) }" to "helper names collide",
            "abstract class Base : Table<Item>(\"items\") { fun findById(value: Long) = value }; object Items : Base() { @FindBy @DeleteBy val id = long(\"id\"); override fun decode(row: Row<Item>) = Item(row[id]) }" to "helper names collide",
            "object Items : Table<Item>(\"items\") { @FindBy @DeleteBy val id = long(\"id\"); override fun decode(row: Row<Item>) = Item(row[id]) }; fun Items.findById(value: Long) = value" to "another extension",
        )
        for ((source, diagnostic) in invalid) {
            fixture.source("Items.kt", imports + dto + source)
            val result = fixture.build(fail = true)
            assertEquals(TaskOutcome.FAILED, result.task(":kspKotlin")?.outcome, result.output)
            assertTrue("Toasty:" in result.output && diagnostic in result.output, result.output)
        }
    }

    @Test(timeout = 240_000)
    fun `lookup columns use domain types and incremental outputs follow annotation and source removal`() {
        val types = """
            package fixture
            import toasty.model.*
            @JvmInline value class Token(val value: Long)
            val tokens = LongCodec.transform(encode = Token::value, decode = ::Token)
            data class Item(val code: Token?, val name: String)
        """.trimIndent()
        val table = """
            package fixture
            import toasty.model.*
            object Items : Table<Item>("items") {
                @FindBy @DeleteBy val code = column("code", tokens.nullable())
                val name = string("name")
                override fun decode(row: Row<Item>) = Item(row[code], row[name])
            }
        """.trimIndent()
        val fixture = Fixture(mapOf("Types.kt" to types, "Items.kt" to table, "User.kt" to user))
        fixture.source("Usage.kt", """
            package fixture
            import toasty.model.*
            fun query(): Query<Item> = Items.findByCode(Token(1))
            fun nullable(): Query<Item> = Items.findByCode(null)
            fun remove(): Command<Long> = Items.deleteByCode(Token(1))
        """.trimIndent())
        fixture.build()
        val initial = fixture.generated("ItemsHelpers").readText()
        val unrelated = fixture.generated("UsersHelpers").readText()
        assertTrue("Token?" in initial, initial)
        assertEquals(TaskOutcome.UP_TO_DATE, fixture.build().task(":kspKotlin")?.outcome)
        fixture.source("Usage.kt", "")
        fixture.source("Items.kt", table.replace("@FindBy @DeleteBy", "@FindBy"))
        fixture.build()
        val findOnly = fixture.generated("ItemsHelpers").readText()
        assertTrue("findByCode" in findOnly && "deleteByCode" !in findOnly)
        fixture.source("Items.kt", table.replace("@FindBy @DeleteBy", "@DeleteBy"))
        fixture.build()
        val deleteOnly = fixture.generated("ItemsHelpers").readText()
        assertTrue("deleteByCode" in deleteOnly && "findByCode" !in deleteOnly)
        fixture.source("Items.kt", table.replace("val name =", "@FindBy @DeleteBy val name ="))
        fixture.build()
        assertTrue("findByName" in fixture.generated("ItemsHelpers").readText())
        assertEquals(unrelated, fixture.generated("UsersHelpers").readText())
        fixture.source("Usage.kt", "")
        fixture.source("Items.kt", table.replace("@FindBy @DeleteBy ", ""))
        fixture.build()
        assertFalse(fixture.generated("ItemsHelpers").exists())
        fixture.source("Items.kt", table)
        fixture.build()
        assertEquals(initial, fixture.generated("ItemsHelpers").readText())
        fixture.source("Items.kt", table.replace("val code = column(\"code\", tokens.nullable())", "val code: Path<Item, NotGeneratedYet> = error(\"deferred\")"))
        val deferred = fixture.build(fail = true)
        assertEquals(TaskOutcome.FAILED, deferred.task(":compileKotlin")?.outcome, deferred.output)
        assertFalse(fixture.generated("ItemsHelpers").exists())
        assertTrue(fixture.source("Items.kt", "").delete())
        fixture.build()
        assertFalse(fixture.generated("ItemsHelpers").exists())
        assertEquals(unrelated, fixture.generated("UsersHelpers").readText())
    }

    @Test(timeout = 240_000)
    fun `lookup generation handles default packages and names that shadow imports and parameters`() {
        val fixture = Fixture(mapOf("Tables.kt" to """
            internal data class Query(val value: Long, val code: String)
            internal object Items : toasty.model.Table<Query>("items") {
                @toasty.model.FindBy @toasty.model.DeleteBy val value = long("value")
                @toasty.model.FindBy @toasty.model.DeleteBy val `when` = string("code")
                val toastyFrom = "reserved"
                override fun decode(row: toasty.model.Row<Query>) = Query(row[value], row[`when`])
            }
            internal fun client(): toasty.model.Query<Query> = Items.findByWhen("x")
            internal fun another() = Items.findByValue(1L)
        """.trimIndent()))
        assertEquals(TaskOutcome.SUCCESS, fixture.build().task(":compileKotlin")?.outcome)
    }

}
