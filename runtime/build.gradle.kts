plugins {
    `java-library`
}

repositories {
    mavenCentral()
}

dependencies {
    api(libs.grpc.stub)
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
