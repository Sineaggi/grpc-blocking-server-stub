plugins {
    `java-library`
}

group = "io.github.sineaggi.grpc.bss"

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
