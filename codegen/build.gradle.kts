plugins {
    application
}

group = "io.github.sineaggi.grpc.bss"
version = "0.1.0"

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
