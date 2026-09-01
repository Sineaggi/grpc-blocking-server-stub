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

val vtPluginExecutable =
    project(":codegen").layout.buildDirectory.file("install/protoc-gen-grpc-vt/bin/protoc-gen-grpc-vt")
val protobufVersion = libs.versions.protobuf.get()
val grpcVersion = libs.versions.grpc.get()

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:$protobufVersion"
    }
    plugins {
        create("grpc") {
            artifact = "io.grpc:protoc-gen-grpc-java:$grpcVersion"
        }
        create("vt") {
            path = vtPluginExecutable.get().asFile.path
        }
    }
    generateProtoTasks {
        all().forEach { task ->
            task.dependsOn(":codegen:installDist")
            task.plugins {
                create("grpc")
                create("vt")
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
