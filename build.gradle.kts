import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.gradle.api.component.AdhocComponentWithVariants
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.ksp) apply false
}

allprojects {
    group = "toasty"
    version = providers.gradleProperty("toastyVersion").orElse("0.1.0-SNAPSHOT").get()
}

subprojects {
    apply(plugin = "org.jetbrains.kotlin.jvm")

    extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
            freeCompilerArgs.add("-Xjdk-release=17")
            allWarningsAsErrors.set(true)
        }
    }
    tasks.withType<JavaCompile>().configureEach {
        sourceCompatibility = "17"
        targetCompatibility = "17"
        options.release.set(17)
    }
    dependencies {
        "testImplementation"(kotlin("test-junit"))
    }
    tasks.withType<Test>().configureEach {
        testLogging { events("failed", "skipped") }
        systemProperty("toasty.build.java.home", System.getProperty("java.home"))
    }

    val baselineTest = tasks.named<Test>("test")
    val toolchains = extensions.getByType<JavaToolchainService>()
    tasks.register<Test>("minimumRuntimeTest") {
        description = "Runs the existing contracts on the minimum supported Java 17 runtime."
        group = "verification"
        val baseline = baselineTest.get()
        dependsOn(baseline)
        testClassesDirs = baseline.testClassesDirs
        classpath = baseline.classpath
        systemProperties(baseline.systemProperties)
        javaLauncher.set(toolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(17)) })
    }

    if (name.startsWith("toasty-")) {
        apply(plugin = "maven-publish")
        extensions.configure<JavaPluginExtension> { withSourcesJar() }
        tasks.withType<Jar>().configureEach {
            from(rootProject.file("LICENSE")) { into("META-INF") }
        }
        extensions.configure<PublishingExtension> {
            publications.create<MavenPublication>("maven") {
                from(components["java"])
                pom.licenses {
                    license {
                        name.set("Apache License, Version 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                        distribution.set("repo")
                    }
                }
            }
            repositories.maven {
                name = "verification"
                url = rootProject.layout.buildDirectory.dir("maven/${project.version}").get().asFile.toURI()
            }
        }
        plugins.withId("java-test-fixtures") {
            val component = components["java"] as AdhocComponentWithVariants
            component.withVariantsFromConfiguration(configurations["testFixturesApiElements"]) { skip() }
            component.withVariantsFromConfiguration(configurations["testFixturesRuntimeElements"]) { skip() }
        }
    }
}

val verifyMilestone = tasks.register("verifyMilestone") {
    group = "verification"
    description = "Verifies the supported database contracts and independent consumers on build and minimum runtimes."
    dependsOn(subprojects.map { "${it.path}:check" })
    dependsOn(subprojects.map { "${it.path}:minimumRuntimeTest" })
    dependsOn(":examples:quickstart:run")
}

tasks.register<Zip>("mavenBundle") {
    group = "distribution"
    description = "Packages the verified version's file Maven repository for transfer to an application."
    dependsOn(verifyMilestone)
    from(layout.buildDirectory.dir("maven/${project.version}"))
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    archiveFileName.set("toasty-kt-${project.version}-maven.zip")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
