plugins {
    `java-library`
    id("grpcbss.java-conventions")
    id("grpcbss.publish-conventions")
}

dependencies {
    api(libs.grpc.stub)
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
        register<MavenPublication>("mavenJava") {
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
