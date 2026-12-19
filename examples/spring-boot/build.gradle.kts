plugins {
    id("grpcbss.example-conventions")
    `java-test-fixtures`
}

// The application itself names no transport: Spring gRPC picks one from the runtime classpath.
// Each test suite below supplies exactly one, and runs the same tests (from testFixtures) against it.
dependencies {
    implementation(platform(libs.spring.boot.dependencies))
    implementation(libs.spring.boot.starter.grpc.server)
    implementation(libs.grpc.stub)
    implementation(libs.grpc.protobuf)
    implementation(project(":runtime"))

    testFixturesApi(platform(libs.spring.boot.dependencies))
    testFixturesApi(libs.spring.boot.starter.test)
    testFixturesImplementation(libs.spring.boot.starter.grpc.server)
    testFixturesImplementation(libs.grpc.stub)
    testFixturesImplementation(libs.grpc.protobuf)
}

testing {
    suites {
        named<JvmTestSuite>("test") {
            dependencies {
                implementation(testFixtures(project()))
                runtimeOnly(libs.grpc.netty.shaded)
            }
        }
        register<JvmTestSuite>("testNetty") {
            useJUnitJupiter()
            dependencies {
                implementation(project())
                implementation(testFixtures(project()))
                runtimeOnly(libs.grpc.netty)
            }
        }
        register<JvmTestSuite>("testServlet") {
            useJUnitJupiter()
            dependencies {
                implementation(project())
                implementation(testFixtures(project()))
                runtimeOnly(libs.spring.boot.starter.webmvc)
                runtimeOnly(libs.grpc.servlet.jakarta)
                // The tests' client transport; unlike Netty, Spring gRPC never starts a server for it.
                runtimeOnly(libs.grpc.okhttp)
            }
        }
    }
}

tasks.named("check") {
    dependsOn(testing.suites.named("testNetty"), testing.suites.named("testServlet"))
}
