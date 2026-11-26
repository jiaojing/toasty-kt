pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { mavenCentral() }
}

rootProject.name = "toasty-kt"
include("toasty-core", "toasty-runtime", "toasty-driver-jdbc", "toasty-driver-sqlite", "toasty-driver-postgres")
include("toasty-model", "toasty-ksp")
include(":examples:quickstart")
include(":tests:consumer")
