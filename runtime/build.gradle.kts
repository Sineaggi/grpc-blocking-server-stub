plugins {
    `java-library`
    `maven-publish`
}

group = "io.github.sineaggi.grpc.bss"
version = "0.1.0-SNAPSHOT"

dependencies {
    api(libs.grpc.stub)
    testImplementation(libs.grpc.inprocess)
}

testing {
    suites {
        val test = named<JvmTestSuite>("test") {
            useJUnitJupiter("6.0.1")
        }
    }
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

tasks.named<JavaCompile>("compileJava") {
    options.release.set(8)
}

tasks.named<Jar>("jar") {
    manifest {
        attributes["Implementation-Title"] = project.name
        attributes["Implementation-Version"] = project.version.toString()
        attributes["Implementation-Vendor"] = "Clayton Walker"
    }
}

publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            artifactId = "grpc-bss-runtime"
            from(components["java"])
            pom {
                name.set("grpc-blocking-server-stub-runtime")
                description.set(
                    "Runtime support for generated blocking gRPC server stubs (BlockingServerCall, " +
                        "BlockingResponseWriter, BlockingCallDispatcher).")
                url.set("https://github.com/Sineaggi/grpc-blocking-server-stub")
                licenses {
                    license {
                        name.set("Apache-2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    }
                }
                developers {
                    developer {
                        name.set("Clayton Walker")
                    }
                }
                scm {
                    connection.set("scm:git:git@github.com:Sineaggi/grpc-blocking-server-stub.git")
                    developerConnection.set("scm:git:git@github.com:Sineaggi/grpc-blocking-server-stub.git")
                    url.set("https://github.com/Sineaggi/grpc-blocking-server-stub")
                }
            }
        }
    }
    repositories {
        maven {
            name = "centralSnapshots"
            url = uri("https://central.sonatype.com/repository/maven-snapshots/")
            credentials(PasswordCredentials::class)
        }
    }
}
