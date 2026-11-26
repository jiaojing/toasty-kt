plugins {
    application
    alias(libs.plugins.ksp)
}

dependencies {
    implementation(project(":toasty-runtime"))
    implementation(project(":toasty-driver-sqlite"))
    implementation(project(":toasty-model"))
    implementation(libs.coroutines)
    ksp(project(":toasty-ksp"))
}

application { mainClass.set("toasty.example.MainKt") }
