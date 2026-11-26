plugins { `java-library`; `java-test-fixtures` }

dependencies {
    api(project(":toasty-runtime"))
    testImplementation(project(":toasty-driver-sqlite"))
    testImplementation(libs.coroutines)
    testFixturesImplementation(kotlin("test-junit"))
    testFixturesImplementation(libs.coroutines)
}
