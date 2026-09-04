plugins {
    id("java")
    id("jacoco")
}

group = "io.github.sineaggi.grpc.bss"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

testing {
    suites {
        named<JvmTestSuite>("test") {
            useJUnitJupiter("6.0.1")
            targets.configureEach {
                testTask.configure {
                    finalizedBy(tasks.jacocoTestReport)
                }
            }
        }
    }
}

tasks.jacocoTestReport {
    reports {
        html.required = true
    }
}
