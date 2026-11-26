dependencies { testImplementation(gradleTestKit()) }

tasks.test {
    val repository = rootProject.layout.buildDirectory.dir("maven/${project.version}")
    rootProject.subprojects.filter { it.name.startsWith("toasty-") }.forEach {
        dependsOn("${it.path}:publishMavenPublicationToVerificationRepository")
    }
    inputs.dir(repository).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("toasty.repository", repository.get().asFile.absolutePath)
    systemProperty("toasty.version", project.version.toString())
    systemProperty("toasty.kotlin.version", libs.versions.kotlin.get())
    systemProperty("toasty.ksp.version", libs.versions.ksp.get())
    systemProperty("toasty.coroutines.version", libs.versions.coroutines.get())
    systemProperty("toasty.gradle.home", gradle.gradleHomeDir!!.absolutePath)
    systemProperty("toasty.gradle.user.home", gradle.gradleUserHomeDir.absolutePath)
    systemProperty("toasty.testkit", layout.buildDirectory.dir("testkit").get().asFile.absolutePath)
}
