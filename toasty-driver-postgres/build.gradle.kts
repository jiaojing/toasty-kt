plugins { `java-library` }

dependencies {
    api(project(":toasty-driver-jdbc"))
    compileOnly(libs.postgres)
    testImplementation(project(":toasty-model"))
    testImplementation(testFixtures(project(":toasty-model")))
    testImplementation(libs.coroutines)
    testImplementation(libs.postgres)
    testImplementation(libs.hikari)
    testImplementation(libs.embedded.postgres)
    testImplementation(enforcedPlatform(libs.postgres.binaries))
    if (System.getProperty("os.arch") in setOf("aarch64", "arm64")) {
        testRuntimeOnly(if (System.getProperty("os.name").startsWith("Mac")) libs.postgres.darwin.arm64 else libs.postgres.linux.arm64)
    }
}
