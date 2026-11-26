dependencies {
    implementation(libs.ksp.api)
    implementation(libs.kotlinpoet)
    implementation(libs.kotlinpoet.ksp)
    testImplementation(gradleTestKit())
}

tasks.test {
    val processorClasspath = configurations.runtimeClasspath
    inputs.files(processorClasspath).withPathSensitivity(PathSensitivity.NONE)
    systemProperty("toasty.processor.classpath", processorClasspath.get().asPath)
    listOf("toasty-ksp", "toasty-model", "toasty-runtime", "toasty-core").forEach { module ->
        val artifact = project(":$module").tasks.named<Jar>("jar")
        dependsOn(artifact)
        inputs.file(artifact.flatMap { it.archiveFile }).withPathSensitivity(PathSensitivity.NONE)
        systemProperty("toasty.jar.$module", artifact.get().archiveFile.get().asFile.absolutePath)
    }
    systemProperty("toasty.root", rootProject.projectDir.absolutePath)
    systemProperty("toasty.kotlin.version", libs.versions.kotlin.get())
    systemProperty("toasty.ksp.version", libs.versions.ksp.get())
    systemProperty("toasty.gradle.home", gradle.gradleHomeDir!!.absolutePath)
    systemProperty("toasty.gradle.user.home", gradle.gradleUserHomeDir.absolutePath)
}
