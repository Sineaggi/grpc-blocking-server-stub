plugins {
    application
}

group = "io.github.sineaggi.grpc.bss"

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
