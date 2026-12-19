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
        withType<JvmTestSuite>().configureEach {
            useJUnitJupiter("6.0.1")
            targets.configureEach {
                testTask.configure {
                    // Every test in every module gets a ceiling: this project's core failure
                    // mode is a handle that blocks forever, and a hang must fail CI, not stall
                    // it. Override per test with @Timeout where a longer wait is legitimate.
                    systemProperty("junit.jupiter.execution.timeout.default", "30 s")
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
