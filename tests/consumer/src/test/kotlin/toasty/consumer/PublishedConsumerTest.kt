package toasty.consumer

import java.io.File
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.*

class PublishedConsumerTest {
    @Rule @JvmField val temporary = TemporaryFolder()

    @Test(timeout = 240_000)
    fun `published coordinates support an independent application without KSP`() = consumer(withKsp = false)

    @Test(timeout = 240_000)
    fun `published processor and transitive dependencies generate runnable helpers in an independent application`() = consumer(withKsp = true)

    private fun consumer(withKsp: Boolean) {
        val directory = temporary.newFolder()
        val version = System.getProperty("toasty.version")
        val repository = File(System.getProperty("toasty.repository")).toURI()
        val metadata = if (withKsp) "" else "metadataSources { mavenPom(); ignoreGradleMetadataRedirection() }"
        File(directory, "settings.gradle.kts").writeText("""
            pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
            dependencyResolutionManagement {
                repositories {
                    maven { url = uri("$repository"); content { includeGroup("toasty") }; $metadata }
                    mavenCentral { content { excludeGroup("toasty") } }
                }
            }
            rootProject.name = "published-consumer"
        """.trimIndent())
        val plugin = if (withKsp) "id(\"com.google.devtools.ksp\") version \"${System.getProperty("toasty.ksp.version")}\"" else ""
        val processor = if (withKsp) "ksp(\"toasty:toasty-ksp:$version\")" else ""
        File(directory, "build.gradle.kts").writeText("""
            plugins {
                kotlin("jvm") version "${System.getProperty("toasty.kotlin.version")}"
                application
                $plugin
            }
            dependencies {
                implementation("toasty:toasty-model:$version")
                implementation("toasty:toasty-driver-sqlite:$version")
                implementation("toasty:toasty-driver-postgres:$version")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:${System.getProperty("toasty.coroutines.version")}")
                $processor
            }
            kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
            java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
            application { mainClass.set("client.MainKt") }
            tasks.named<JavaExec>("run") {
                executable = file(providers.gradleProperty("consumerJavaHome").get() + "/bin/java").absolutePath
            }
            tasks.register("verifyRuntime") {
                doLast {
                    val names = configurations.runtimeClasspath.get().resolve().map { it.name }
                    check(names.none { it.contains("junit") || it.contains("test-fixtures") || it.contains("serialization") || it.contains("Hikari") || it.contains("postgresql") || it.contains("kotlinpoet") || it.contains("symbol-processing") })
                }
            }
        """.trimIndent())
        File(directory, "gradle.properties").writeText("org.gradle.jvmargs=-Xmx512m\nksp.incremental=true\n")
        val lookup = if (withKsp) "Documents.findById(1)" else "Documents.where { id eq 1L }"
        val remove = if (withKsp) "Documents.deleteById(1)" else "Documents.where { id eq 1L }.delete()"
        val phaseLookup = if (withKsp) "Documents.findByPhase(Phase.NEW)" else "Documents.where { phase eq Phase.NEW }"
        val source = File(directory, "src/main/kotlin/client/Main.kt")
        source.parentFile.mkdirs()
        source.writeText("""
            package client
            import java.nio.file.Files
            import kotlinx.coroutines.runBlocking
            import toasty.Database
            import toasty.model.*
            import toasty.sqlite.SqliteConnector
            import toasty.postgres.PostgresConnector
            import toasty.sql.sql

            enum class Phase { NEW, DONE }
            data class Document(val id: Long, val payload: String?, val phase: Phase = Phase.NEW)
            object Documents : Table<Document>("documents") {
                @FindBy @DeleteBy val id = long("id")
                val payload = column("payload", JsonCodec).nullable()
                @FindBy val phase = string("phase").transform(encode = Phase::name, decode = Phase::valueOf)
                val revision = long("revision")
                override val primaryKey = PrimaryKey(id)
                init { unique(phase, revision) }
                override fun decode(row: Row<Document>) = Document(row[id], row[payload], row[phase])
            }
            val PhaseMapping = mapping<Phase> {
                val phase = string("phase").transform(encode = Phase::name, decode = Phase::valueOf)
                phase
            }

            private suspend fun exercise() {
                check(Runtime.version().feature() == ${Runtime.version().feature()})
                val path = Files.createTempFile("toasty-published-", ".db")
                try {
                    val connector = SqliteConnector(path)
                    val schema = schemaOf(Documents)
                    connector.createSchema(schema)
                    val db = Database(schema, connector)
                    val command = Documents.insert { it[id] = 1L; it[phase] = Phase.NEW; it[revision] = 0L; it[payload] = "null" }.returning().one()
                    val unopened = java.lang.reflect.Proxy.newProxyInstance(
                        javax.sql.DataSource::class.java.classLoader, arrayOf(javax.sql.DataSource::class.java),
                    ) { _, _, _ -> error("Preview must not acquire a connection") } as javax.sql.DataSource
                    check(Database(schema, PostgresConnector(unopened)).preview(command).parameterSets.single().last().type.scalar == JsonCodec.type.scalar)
                    check(db.preview(command).parameterSets.single().last().type == JsonCodec.type.copy(nullable = true))
                    db.transaction { tx ->
                        check(command.runOn(tx) == Document(1, "null"))
                        check($lookup.one().runOn(tx) == Document(1, "null"))
                        check($phaseLookup.one().runOn(tx).phase == Phase.NEW)
                        check(sql("SELECT ? AS phase").bind(Phase.DONE, Documents.phase.codec).rows(PhaseMapping).one().runOn(tx) == Phase.DONE)
                        val ids = Documents.select { id }.distinct().orderBy { id.asc() }
                        check(ids.limit(1).offset(0).one().runOn(tx) == 1L)
                        check(ids.offset(1).oneOrNull().runOn(tx) == null)
                        check("LIMIT" !in Database(schema, PostgresConnector(unopened)).preview(ids.offset(1)).text)
                        val total = Documents.count().alias("row_count")
                        check(Documents.select { total }.having { total gt 0L }.one().runOn(tx) == 1L)
                        check(Documents.select { (id * 2L).max() }.one().runOn(tx) == 2L)
                        check(Documents.where { id eq 1L }.update { it[id] = id + 1L }.returning().one().runOn(tx) == Document(2, "null"))
                        check(Documents.where { id eq 2L }.update { it[id] = id - 1L }.returning(Documents.id).one().runOn(tx) == 1L)
                        check(sql("SELECT ?").bind(null, JsonCodec.nullable()).rows(JsonCodec.nullable()).one().runOn(tx) == null)
                    }
                    val proposal = Documents.insert { it[id] = 1L; it[phase] = Phase.NEW; it[revision] = 0L; it[payload] = "{}" }
                    check(proposal.onConflict(Documents.id).doNothing().returning().oneOrNull().runOn(db) == null)
                    val upsert = proposal.onConflict(Documents.id).doUpdate { it[Documents.payload] = incoming(Documents.payload) }
                    check("ON CONFLICT" in Database(schema, PostgresConnector(unopened)).preview(upsert).text)
                    check(upsert.returning().one().runOn(db) == Document(1, "{}"))
                    check($remove.returning().one().runOn(db) == Document(1, "{}"))
                    Documents.insert { it[id] = 2L; it[phase] = Phase.DONE; it[revision] = 0L; it[payload] = "false" }.runOn(db)
                    val grouped = Documents.insert { it[id] = 3L; it[phase] = Phase.DONE; it[revision] = 0L; it[payload] = "true" }
                        .onConflict(Documents.revision, Documents.phase).doUpdate { it[Documents.payload] = incoming(Documents.payload) }
                    check("ON CONFLICT" in Database(schema, PostgresConnector(unopened)).preview(grouped).text)
                    check(grouped.returning().one().runOn(db) == Document(2, "true", Phase.DONE))
                    println("PUBLISHED_CONSUMER_OK java=" + Runtime.version())
                } finally { Files.deleteIfExists(path) }
            }

            fun main() = runBlocking { exercise() }
        """.trimIndent())
        val result = GradleRunner.create()
            .withProjectDir(directory)
            .withGradleInstallation(File(System.getProperty("toasty.gradle.home")))
            .withTestKitDir(File(System.getProperty("toasty.testkit")))
            .withEnvironment(System.getenv() + ("JAVA_HOME" to System.getProperty("toasty.build.java.home")))
            .withArguments("run", "verifyRuntime", "--console=plain", "--stacktrace", "--max-workers=2",
                "-PconsumerJavaHome=" + System.getProperty("java.home"),
                "--gradle-user-home", System.getProperty("toasty.gradle.user.home"))
            .build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":run")?.outcome)
        assertTrue("PUBLISHED_CONSUMER_OK" in result.output)
        assertEquals(withKsp, result.task(":kspKotlin") != null)
    }
}
