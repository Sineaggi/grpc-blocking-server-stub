plugins {
    `kotlin-dsl`
}

repositories {
    gradlePluginPortal()
    mavenCentral()
}

dependencies {
    implementation(libs.protobuf.gradlePlugin)
    implementation(libs.errorprone.gradlePlugin)
    implementation(libs.nullaway.gradlePlugin)
}
