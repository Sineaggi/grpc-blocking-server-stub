plugins {
    java
    alias(libs.plugins.protobuf)
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(libs.protobuf.java)
    implementation(libs.grpc.stub)
    implementation(libs.grpc.protobuf)
    implementation(project(":runtime"))
    testImplementation(libs.grpc.inprocess)
}

val vtPluginDistributionDeps = configurations.dependencyScope("vtPluginDistributionDeps")

val vtPluginDistribution =
    configurations.resolvable("vtPluginDistribution") {
        extendsFrom(vtPluginDistributionDeps)
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class, "grpcvt-plugin-distribution"))
        }
    }

dependencies {
    add(vtPluginDistributionDeps.name, project(":codegen"))
}

val vtPluginExecutable = vtPluginDistribution.map { it.singleFile.resolve("bin/protoc-gen-grpc-vt") }

protobuf {
    protoc {
        artifact = libs.protoc.get().toString()
    }
    plugins {
        register("grpc") {
            artifact = libs.grpcProtocGenGrpcJava.get().toString()
        }
        register("grpcvt") {
            path = vtPluginExecutable.get().path
        }
    }
    generateProtoTasks {
        all().configureEach {
            inputs.files(vtPluginDistribution)
            plugins {
                register("grpc")
                register("grpcvt")
            }
        }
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
