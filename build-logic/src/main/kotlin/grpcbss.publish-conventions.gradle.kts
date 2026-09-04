plugins {
    id("java")
    `maven-publish`
    signing
}

tasks.named<JavaCompile>("compileJava") {
    options.release = 8
}

// Central requires a sources and a javadoc jar alongside every published artifact.
//
// Deliberately not JavaPluginExtension.withSourcesJar()/withJavadocJar() -- confirmed by
// bisecting (same technique as the credentials(Class) bug) that those specific methods break
// Isolated Projects the same way: build succeeds with -Dorg.gradle.isolated-projects=false, fails
// without it, and reverting just this pair of calls (while leaving everything else, including
// codegen's tasks.named("sourcesJar")/("javadocJar") references, untouched) fixes it. Apparently
// another core Gradle API not yet audited for Isolated Projects compatibility. Built manually and
// attached generically to every MavenPublication below instead, which works uniformly for both
// runtime's from(components["java"]) publication and codegen's manual fat-jar-only one.
val sourcesJar =
    tasks.register<Jar>("sourcesJar") {
        archiveClassifier = "sources"
        from(sourceSets.main.map { it.allSource })
    }

val javadocJar =
    tasks.register<Jar>("javadocJar") {
        archiveClassifier = "javadoc"
        from(tasks.named("javadoc"))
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
                0 -> "0.2.0-SNAPSHOT"
                1 -> tags.single().removePrefix("v")
                else -> throw GradleException("HEAD has ambiguous release tags: $tags")
            }
        }
        .get()

val isReleaseVersion = !version.toString().endsWith("SNAPSHOT")

// No publishing.repositories block here anymore -- nmcp (configured in settings.gradle.kts)
// uploads directly via the Central Portal API instead of maven-publish PUTting to a repository.
// It stages whatever's already on each project's existing MavenPublication (built below), so
// everything else in this file -- the publication, its POM, and the signing setup -- is unchanged.
publishing {
    publications {
        withType<MavenPublication>().configureEach {
            artifact(sourcesJar)
            artifact(javadocJar)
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

signing {
    // The signing subkey's id/secret/passphrase, never the primary key. Absent on machines that
    // just run test/build/publishToMavenLocal for a SNAPSHOT; only required (below) when
    // actually publishing a real release.
    val signingKeyId = providers.gradleProperty("signingKeyId").orNull
    val signingKey = providers.gradleProperty("signingKey").orNull
    val signingPassword = providers.gradleProperty("signingPassword").orNull
    useInMemoryPgpKeys(signingKeyId, signingKey, signingPassword)

    // Sign the whole (lazy) publications container, not a specific named publication -- this
    // script runs before each module's own build.gradle.kts registers its "mavenJava"
    // publication, so indexing a specific name here would fail with "publication not found".
    sign(publishing.publications)

    // Not gradle.taskGraph.hasTask(...) -- Isolated Projects forbids a project from inspecting
    // tasks created by other projects in the task graph. isReleaseVersion alone is also what we
    // actually want: publishToMavenLocal on a real release version should sign too, so signatures
    // can be rehearsed locally before ever publishing for real.
    setRequired(isReleaseVersion)
}
