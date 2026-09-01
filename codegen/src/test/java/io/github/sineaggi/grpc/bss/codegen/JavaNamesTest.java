package io.github.sineaggi.grpc.bss.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.protobuf.DescriptorProtos.DescriptorProto;
import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.DescriptorProtos.FileOptions;
import com.google.protobuf.Descriptors;
import com.google.protobuf.Descriptors.FileDescriptor;
import com.squareup.javapoet.ClassName;
import org.junit.jupiter.api.Test;

class JavaNamesTest {

  private static FileDescriptor fileWithJavaPackage() {
    FileDescriptorProto proto =
        FileDescriptorProto.newBuilder()
            .setName("helloworld.proto")
            .setPackage("helloworld")
            .setOptions(
                FileOptions.newBuilder()
                    .setJavaPackage("org.example.helloworld")
                    .setJavaMultipleFiles(true))
            .addMessageType(DescriptorProto.newBuilder().setName("HelloRequest"))
            .addMessageType(
                DescriptorProto.newBuilder()
                    .setName("Outer")
                    .addNestedType(DescriptorProto.newBuilder().setName("Inner")))
            .build();
    return TestDescriptors.link(proto);
  }

  private static FileDescriptor fileWithoutJavaPackage() {
    FileDescriptorProto proto =
        FileDescriptorProto.newBuilder()
            .setName("helloworld.proto")
            .setPackage("helloworld")
            .setOptions(FileOptions.newBuilder().setJavaMultipleFiles(true))
            .build();
    return TestDescriptors.link(proto);
  }

  @Test
  void javaPackage_usesJavaPackageOptionWhenSet() {
    assertEquals("org.example.helloworld", JavaNames.javaPackage(fileWithJavaPackage()));
  }

  @Test
  void javaPackage_fallsBackToProtoPackage() {
    assertEquals("helloworld", JavaNames.javaPackage(fileWithoutJavaPackage()));
  }

  @Test
  void messageClassName_resolvesTopLevelMessage() {
    FileDescriptor file = fileWithJavaPackage();
    ClassName name = JavaNames.messageClassName(file.findMessageTypeByName("HelloRequest"));
    assertEquals(ClassName.get("org.example.helloworld", "HelloRequest"), name);
  }

  @Test
  void messageClassName_throwsWhenMultipleFilesNotSet() {
    FileDescriptorProto proto =
        FileDescriptorProto.newBuilder()
            .setName("helloworld.proto")
            .setPackage("helloworld")
            .setOptions(FileOptions.newBuilder().setJavaPackage("org.example.helloworld"))
            .addMessageType(DescriptorProto.newBuilder().setName("HelloRequest"))
            .build();
    FileDescriptor file = TestDescriptors.link(proto);

    assertThrows(
        IllegalArgumentException.class,
        () -> JavaNames.messageClassName(file.findMessageTypeByName("HelloRequest")));
  }

  @Test
  void messageClassName_resolvesCrossPackageMessage() {
    FileDescriptorProto barProto =
        FileDescriptorProto.newBuilder()
            .setName("bar.proto")
            .setPackage("foo.bar")
            .setOptions(
                FileOptions.newBuilder().setJavaPackage("foo.bar").setJavaMultipleFiles(true))
            .addMessageType(DescriptorProto.newBuilder().setName("Req"))
            .build();
    FileDescriptor barFile = TestDescriptors.link(barProto);

    ClassName name = JavaNames.messageClassName(barFile.findMessageTypeByName("Req"));

    assertEquals(ClassName.get("foo.bar", "Req"), name);
  }

  @Test
  void messageClassName_throwsForNestedType() {
    FileDescriptor file = fileWithJavaPackage();
    Descriptors.Descriptor inner =
        file.findMessageTypeByName("Outer").findNestedTypeByName("Inner");

    assertThrows(IllegalArgumentException.class, () -> JavaNames.messageClassName(inner));
  }

  @Test
  void serviceImplBaseClassName_buildsNestedClassName() {
    ClassName name = JavaNames.serviceImplBaseClassName(fileWithJavaPackage(), "Greeter");
    assertEquals(
        ClassName.get("org.example.helloworld", "GreeterGrpc").nestedClass("GreeterImplBase"),
        name);
  }

  @Test
  void blockingGrpcClassName_buildsTopLevelClassName() {
    ClassName name = JavaNames.blockingGrpcClassName(fileWithJavaPackage(), "Greeter");
    assertEquals(ClassName.get("org.example.helloworld", "GreeterBlockingGrpc"), name);
  }

  @Test
  void methodJavaName_lowercasesOnlyFirstCharacter() {
    assertEquals("sayHello", JavaNames.methodJavaName("SayHello"));
    assertEquals("getHTTPStatus", JavaNames.methodJavaName("GetHTTPStatus"));
  }

  @Test
  void methodJavaName_mangliesReservedWordWithTrailingUnderscore() {
    assertEquals("class_", JavaNames.methodJavaName("Class"));
  }

  @Test
  void methodJavaName_mangliesOtherReservedWords() {
    assertEquals("new_", JavaNames.methodJavaName("New"));
    assertEquals("static_", JavaNames.methodJavaName("Static"));
  }

  @Test
  void methodJavaName_leavesNonCollidingNameUnaffected() {
    assertEquals("sayHello", JavaNames.methodJavaName("SayHello"));
  }

  @Test
  void methodJavaName_throwsIllegalArgumentExceptionForEmptyName() {
    assertThrows(IllegalArgumentException.class, () -> JavaNames.methodJavaName(""));
  }
}
