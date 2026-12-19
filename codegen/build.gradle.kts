plugins {
    application
    id("grpcbss.java-conventions")
    id("grpcbss.publish-conventions")
}

dependencies {
    implementation(libs.protobuf.java)
    implementation(libs.javapoet)
    // Annotations only; nothing here needs jspecify at run time (a missing annotation class is
    // ignored by the JVM), so it stays off the POM.
    compileOnly(libs.jspecify)
}

application {
    mainClass = "io.github.sineaggi.grpc.bss.codegen.Main"
    applicationName = "protoc-gen-grpc-bss"
}

// The thin jar: just this module's classes, with protobuf-java and javapoet declared as ordinary
// POM dependencies. Runnable via "java -cp <thin jar + deps> io.github.sineaggi.grpc.bss.codegen.Main".
// Published as the classifier-less main artifact, so plain group:artifact:version coordinates
// resolve to a regular library.
tasks.named<Jar>("jar") {
    manifest {
        attributes["Main-Class"] = application.mainClass.get()
        attributes["Implementation-Title"] = application.applicationName
        attributes["Implementation-Version"] = project.version.toString()
    }
}

// The fat jar: the same classes with protobuf-java and javapoet merged in, so "java -jar" works
// with no classpath. This is the one protobuf-gradle-plugin can consume: it generates a
// platform-appropriate `java -jar` trampoline for any resolved plugin artifact whose file name ends
// in .jar, but its artifact coordinate parsing *always* supplies a classifier (defaulting to the
// osdetector one, e.g. osx-aarch_64) and an extension (defaulting to exe), and an empty classifier
// is dropped by tokenize(). So a classifier-less jar can never be reached via `artifact = ...`;
// this one is published under the "all" classifier, reachable as
//     io.github.sineaggi.grpc.bss:grpc-bss-codegen:<version>:all@jar
val fatJar =
    tasks.register<Jar>("fatJar") {
        group = BasePlugin.BUILD_GROUP
        description = "Assembles the self-contained protoc-gen-grpc-bss jar (classifier 'all')."
        archiveClassifier = "all"
        manifest {
            attributes["Main-Class"] = application.mainClass.get()
            attributes["Implementation-Title"] = application.applicationName
            attributes["Implementation-Version"] = project.version.toString()
        }
        from(sourceSets.main.map { it.output })
        from(configurations.runtimeClasspath.map { rc -> rc.map { if (it.isDirectory) it else zipTree(it) } }) {
            exclude("META-INF/MANIFEST.MF", "META-INF/maven/**")
        }
    }

// Shares the fat jar with other projects in this build (the examples) as a proper variant -- the
// Gradle-idiomatic way to hand a task output across projects, and the same file external consumers
// get from Maven Central under the "all" classifier. Not an installDist launcher script: the examples
// should exercise the exact artifact and the same `java -jar` trampoline route as everyone else.
val bssPluginJar =
    configurations.consumable("bssPluginJar") {
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class, "grpc-bss-plugin-jar"))
        }
    }

artifacts {
    add(bssPluginJar.name, fatJar)
}

publishing {
    publications {
        register<MavenPublication>("maven") {
            artifactId = "grpc-bss-codegen"
            // Thin jar + POM dependencies as the main artifact (sources/javadoc jars are attached
            // by grpcbss.publish-conventions)...
            from(components["java"])
            // ...plus the fat jar alongside it under its own "all" classifier.
            artifact(fatJar)
            pom {
                name = "protoc-gen-grpc-bss"
                description =
                    "protoc plugin generating blocking gRPC server stubs. The classifier-less jar is a " +
                        "regular library with POM dependencies; the \"all\" classifier is a self-contained " +
                        "fat jar runnable via \"java -jar\" and usable as a protobuf-gradle-plugin artifact."
            }
        }
    }
}
