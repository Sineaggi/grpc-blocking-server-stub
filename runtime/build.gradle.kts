plugins {
    `java-library`
    id("grpcbss.java-conventions")
    id("grpcbss.publish-conventions")
}

dependencies {
    api(libs.grpc.stub)
    // api, not implementation: the @NullMarked/@Nullable annotations on this module's public
    // types (and on generated code, which defaults to nullness=jspecify) only mean something to
    // Kotlin and to Java nullness checkers if the annotation classes are on the consumer's
    // compile classpath. Every consumer of generated code already depends on this module.
    api(libs.jspecify)
    testImplementation(libs.grpc.inprocess)
}

tasks.named<Jar>("jar") {
    manifest {
        attributes["Implementation-Title"] = project.name
        attributes["Implementation-Version"] = project.version.toString()
    }
}

publishing {
    publications {
        register<MavenPublication>("maven") {
            artifactId = "grpc-bss-runtime"
            from(components["java"])
            pom {
                name = "grpc-blocking-server-stub-runtime"
                description =
                    "Runtime support for generated blocking gRPC server stubs (BlockingServerCall, " +
                        "BlockingResponseWriter, BlockingCallDispatcher)."
            }
        }
    }
}
