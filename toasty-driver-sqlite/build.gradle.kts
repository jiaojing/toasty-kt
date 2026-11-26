plugins { `java-library` }

dependencies {
    api(project(":toasty-driver-jdbc"))
    implementation(libs.coroutines)
    implementation(libs.sqlite)
    testImplementation(project(":toasty-runtime"))
    testImplementation(testFixtures(project(":toasty-model")))
}
