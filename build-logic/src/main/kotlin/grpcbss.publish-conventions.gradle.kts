plugins {
    id("java")
    `maven-publish`
}

tasks.named<JavaCompile>("compileJava") {
    options.release = 8
}

tasks.withType<Jar>().configureEach {
    manifest {
        attributes["Implementation-Vendor"] = "Clayton Walker"
    }
}

// HEAD's release tags (there should be at most one), read once at configuration time. Reading
// process output through providers.exec (rather than a raw ProcessBuilder/"".execute()) is what
// keeps this compatible with the configuration cache: Gradle tracks the command's output as a
// configuration input and re-runs it to check for staleness, instead of baking in a snapshot.
val releaseTagsAtHead: Provider<List<String>> =
    providers.exec { commandLine("git", "tag", "--points-at", "HEAD") }
        .standardOutput.asText
        .map { output ->
            output.lines().map { it.trim() }.filter { it.matches(Regex("""v\d+\.\d+\.\d+""")) }
        }

version =
    releaseTagsAtHead
        .map { tags ->
            when (tags.size) {
                0 -> "0.1.0-SNAPSHOT"
                1 -> tags.single().removePrefix("v")
                else -> throw GradleException("HEAD has ambiguous release tags: $tags")
            }
        }
        .get()

publishing {
    repositories {
        maven {
            name = "centralSnapshots"
            url = uri("https://central.sonatype.com/repository/maven-snapshots/")
            credentials(PasswordCredentials::class)
        }
    }
    publications {
        withType<MavenPublication>().configureEach {
            pom {
                url = "https://github.com/Sineaggi/grpc-blocking-server-stub"
                licenses {
                    license {
                        name = "Apache-2.0"
                        url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                    }
                }
                developers {
                    developer {
                        name = "Clayton Walker"
                    }
                }
                scm {
                    connection = "scm:git:git@github.com:Sineaggi/grpc-blocking-server-stub.git"
                    developerConnection = "scm:git:git@github.com:Sineaggi/grpc-blocking-server-stub.git"
                    url = "https://github.com/Sineaggi/grpc-blocking-server-stub"
                }
            }
        }
    }
}
