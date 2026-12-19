// An example project: compiles its .proto files with protoc-gen-grpc-java plus this repo's own
// protoc-gen-grpc-bss, built from :codegen.
plugins {
    java
    id("grpcbss.java-conventions")
    id("com.google.protobuf")
}

val libs = versionCatalogs.named("libs")

// The grpcbss plugin is declared exactly as an external consumer would declare it: a Maven
// coordinate for the fat jar under the "all" classifier, handed to protobuf-gradle-plugin as an
// `artifact`. The plugin turns that into its own `protobufToolsLocator_grpcbss` configuration and
// resolves it lazily (at task-graph time as a generateProto input, and again when it writes the
// `java -jar` trampoline), so nothing is resolved while this script is evaluated.
//
// A coordinate needs a repository to resolve against, and this build's codegen is not published
// anywhere it could be fetched from. So the substitution below redirects the module to the
// ":codegen" project's "grpc-bss-plugin-jar" variant -- the same file that gets published under
// the "all" classifier -- and drops the classifier/@jar artifact selector, which only makes sense
// for a repository artifact. The version is a placeholder: substitution matches on group:name
// alone, and the "-SNAPSHOT" suffix matters, because protobuf-gradle-plugin treats a non-SNAPSHOT
// coordinate as immutable and stops tracking the jar's contents as a task input.
val bssPluginCoordinate = "io.github.sineaggi.grpc.bss:grpc-bss-codegen:local-SNAPSHOT:all@jar"

configurations.named { it == "protobufToolsLocator_grpcbss" }.configureEach {
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class, "grpc-bss-plugin-jar"))
    }
    resolutionStrategy.dependencySubstitution {
        substitute(module("io.github.sineaggi.grpc.bss:grpc-bss-codegen"))
            .using(project(":codegen"))
            .withoutArtifactSelectors()
    }
}

protobuf {
    protoc {
        artifact = libs.findLibrary("protoc").get().get().toString()
    }
    plugins {
        register("grpc") {
            artifact = libs.findLibrary("grpcProtocGenGrpcJava").get().get().toString()
        }
        register("grpcbss") {
            artifact = bssPluginCoordinate
        }
    }
    generateProtoTasks {
        all().configureEach {
            plugins {
                register("grpc")
                register("grpcbss")
            }
        }
    }
}
