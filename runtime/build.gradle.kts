plugins {
    `java-library`
}

group = "io.github.sineaggi.grpc.bss"
version = "0.1.0"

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
