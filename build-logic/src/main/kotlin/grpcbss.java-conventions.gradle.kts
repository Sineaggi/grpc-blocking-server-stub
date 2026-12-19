import net.ltgt.gradle.errorprone.CheckSeverity
import net.ltgt.gradle.errorprone.errorprone
import net.ltgt.gradle.nullaway.nullaway

plugins {
    id("java")
    id("jacoco")
    id("net.ltgt.errorprone")
    id("net.ltgt.nullaway")
}

group = "io.github.sineaggi.grpc.bss"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

val libs = versionCatalogs.named("libs")

dependencies {
    errorprone(libs.findLibrary("errorprone-core").get())
    errorprone(libs.findLibrary("nullaway").get())
}

nullaway {
    onlyNullMarked = true
    jspecifyMode = true
}

/**
 * -Werror, so Error Prone's warnings get fixed rather than accumulate -- except under --release 8.
 * There javac warns that jspecify's annotations target ElementType.MODULE, which Java 8 lacks; the
 * warning has no lint category to turn off, so it would fail every compile. NullAway and Error
 * Prone's error-level checks still fail those compiles. Read at execution time, so it sees the
 * task's final release whichever plugin sets it.
 */
class FailOnWarnings(@get:Input @get:Optional val release: Provider<Int>) :
    CommandLineArgumentProvider {
    override fun asArguments(): List<String> =
        if (release.orNull == 8) emptyList() else listOf("-Werror")
}

tasks.withType<JavaCompile>().configureEach {
    val compilesMain = name == JavaPlugin.COMPILE_JAVA_TASK_NAME
    // -options silences javac's notice that --release 8 is old, which is a deliberate choice.
    options.compilerArgs.add("-Xlint:-options")
    options.compilerArgumentProviders.add(FailOnWarnings(options.release))
    options.errorprone {
        // protoc's own java and grpc output is not ours to fix; this repo's grpcbss output is
        // checked like hand-written code, since it is what the codegen module ships.
        excludedPaths = ".*/build/generated/sources/proto/[^/]+/(java|grpc)/.*"
        // Production code only: tests sit in the same @NullMarked packages but deliberately
        // break the contract, returning null from a handler to check how the runtime reports it.
        nullaway {
            severity = if (compilesMain) CheckSeverity.ERROR else CheckSeverity.OFF
        }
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
