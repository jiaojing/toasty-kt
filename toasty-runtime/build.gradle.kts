plugins { `java-library` }

dependencies {
    api(project(":toasty-core"))
    implementation(libs.coroutines)
    testImplementation(libs.coroutines)
}
