plugins {
    java
    id("grpcbss.java-conventions")
    alias(libs.plugins.protobuf)
}

// Never published, so it doesn't participate in the git-tag-derived versioning that
// grpcbss.publish-conventions provides to runtime/codegen -- a static placeholder is fine.
version = "0.1.0-SNAPSHOT"

dependencies {
    implementation(libs.protobuf.java)
    implementation(libs.grpc.stub)
    implementation(libs.grpc.protobuf)
    implementation(project(":runtime"))
    testImplementation(libs.grpc.inprocess)
}

val bssPluginDistributionDeps = configurations.dependencyScope("bssPluginDistributionDeps")

val bssPluginDistribution =
    configurations.resolvable("bssPluginDistribution") {
        extendsFrom(bssPluginDistributionDeps)
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class, "grpc-bss-plugin-distribution"))
        }
    }

dependencies {
    add(bssPluginDistributionDeps.name, project(":codegen"))
}

val bssPluginExecutable = bssPluginDistribution.map { it.singleFile.resolve("bin/protoc-gen-grpc-bss") }

protobuf {
    protoc {
        artifact = libs.protoc.get().toString()
    }
    plugins {
        register("grpc") {
            artifact = libs.grpcProtocGenGrpcJava.get().toString()
        }
        register("grpcbss") {
            path = bssPluginExecutable.get().path
        }
    }
    generateProtoTasks {
        all().configureEach {
            inputs.files(bssPluginDistribution)
            plugins {
                register("grpc")
                register("grpcbss")
            }
        }
    }
}
