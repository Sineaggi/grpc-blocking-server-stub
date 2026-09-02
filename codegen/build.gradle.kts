plugins {
    application
    `maven-publish`
}

group = "io.github.sineaggi.grpc.bss"
version = "0.1.0-SNAPSHOT"

dependencies {
    implementation(libs.protobuf.java)
    implementation(libs.javapoet)
}

application {
    mainClass.set("io.github.sineaggi.grpc.bss.codegen.Main")
    applicationName = "protoc-gen-grpc-bss"
}

val bssPluginDistribution =
    configurations.consumable("bssPluginDistribution") {
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class, "grpc-bss-plugin-distribution"))
        }
    }

artifacts {
    add(bssPluginDistribution.name, tasks.named("installDist"))
}

// A self-contained "java -jar"-executable fat jar, published to Maven Central so consumers can
// reference protoc-gen-grpc-bss by coordinate the same way they already do for
// protoc-gen-grpc-java. protobuf-gradle-plugin detects a .jar-suffixed plugin artifact and
// generates the platform-appropriate launcher (a .bat calling `java -jar` on Windows, a
// `#!/bin/sh` doing the same on Unix) at generate time, so this needs no OS-specific packaging.
val fatJar =
    tasks.register<Jar>("fatJar") {
        archiveClassifier.set("all")
        manifest {
            attributes["Main-Class"] = application.mainClass.get()
            attributes["Implementation-Title"] = application.applicationName
            attributes["Implementation-Version"] = project.version.toString()
            attributes["Implementation-Vendor"] = "Clayton Walker"
        }
        from(sourceSets.main.map { it.output })
        from(configurations.runtimeClasspath.map { rc -> rc.map { if (it.isDirectory) it else zipTree(it) } }) {
            exclude("META-INF/MANIFEST.MF", "META-INF/maven/**")
        }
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

publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            artifactId = "grpc-bss-codegen"
            // Just the fat jar -- no separate "thin" jar, and no dependency list in the POM,
            // since protobuf-java and javapoet are already merged into this artifact.
            artifact(fatJar) {
                // Published as the classifier-less main artifact -- there's no separate thin jar
                // to disambiguate from, so a bare group:artifact:version coordinate resolves it.
                classifier = null
            }
            pom {
                name.set("protoc-gen-grpc-bss")
                description.set(
                    "protoc plugin generating blocking gRPC server stubs, run standalone via " +
                        "\"java -jar\".")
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
