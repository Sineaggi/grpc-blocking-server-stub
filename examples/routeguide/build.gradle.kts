plugins {
    id("grpcbss.example-conventions")
}

dependencies {
    implementation(libs.protobuf.java)
    implementation(libs.grpc.stub)
    implementation(libs.grpc.protobuf)
    implementation(project(":runtime"))
    testImplementation(libs.grpc.inprocess)
}
