pluginManagement {
    includeBuild("build-logic")
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
}

plugins {
}

rootProject.name = "grpc-blocking-server-stub"
include("codegen")
include("runtime")
include("example")
