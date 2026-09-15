plugins {
    id("com.diffplug.spotless") version "8.10.2"
}

// Applied at the root only, deliberately. Spotless keeps a shared build service, and applying it
// per module through the convention plugin trips Gradle's "plugin applied to two sibling projects
// using a shared build service" check under this build's included-build setup. From the root it
// formats every module's hand-written sources by path; the example's protoc/grpc/grpcbss output
// under build/ is generated and not ours to reformat.
//
// `check` here depends on spotlessCheck, so the release workflow's `./gradlew build` enforces it;
// CI runs it explicitly. Fix drift with `./gradlew spotlessApply`.
spotless {
    java {
        target("*/src/**/*.java")
        googleJavaFormat("1.36.1")
    }
}
