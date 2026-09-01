plugins {
    application
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(libs.protobuf.java)
    implementation(libs.javapoet)
}

application {
    mainClass.set("grpcvt.codegen.Main")
    applicationName = "protoc-gen-grpc-vt"
}

val vtPluginDistribution =
    configurations.consumable("vtPluginDistribution") {
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class, "grpcvt-plugin-distribution"))
        }
    }

artifacts {
    add(vtPluginDistribution.name, tasks.named("installDist"))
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
