plugins {
    java
    id("grpcbss.java-conventions")
    alias(libs.plugins.protobuf)
}

// Never published, so it doesn't participate in the git-tag-derived versioning that
// grpcbss.publish-conventions provides to runtime/codegen -- a static placeholder is fine.
version = "0.2.0-SNAPSHOT"

dependencies {
    implementation(libs.protobuf.java)
    implementation(libs.grpc.stub)
    implementation(libs.grpc.protobuf)
    implementation(project(":runtime"))
    testImplementation(libs.grpc.inprocess)
}

// Resolves codegen's fat jar (the same file published under the "all" classifier) through its
// "grpc-bss-plugin-jar" variant. Handed to protobuf-gradle-plugin as a .jar `path`, which takes the
// same `java -jar` trampoline route the plugin uses for a published `...:all@jar` artifact -- the
// only difference from an external consumer is how the file is located (project variant here,
// Maven coordinate there), since a coordinate needs a repository to resolve against.
val bssPluginJarDeps = configurations.dependencyScope("bssPluginJarDeps")

val bssPluginJar =
    configurations.resolvable("bssPluginJar") {
        extendsFrom(bssPluginJarDeps)
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class, "grpc-bss-plugin-jar"))
        }
    }

dependencies {
    add(bssPluginJarDeps.name, project(":codegen"))
}

val bssPluginExecutable = bssPluginJar.map { it.singleFile }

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
            inputs.files(bssPluginJar)
            plugins {
                register("grpc")
                register("grpcbss")
            }
        }
    }
}
