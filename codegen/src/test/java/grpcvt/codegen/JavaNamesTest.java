package grpcvt.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.DescriptorProtos.FileOptions;
import com.squareup.javapoet.ClassName;
import org.junit.jupiter.api.Test;

class JavaNamesTest {

  private static FileDescriptorProto fileWithJavaPackage() {
    return FileDescriptorProto.newBuilder()
        .setName("helloworld.proto")
        .setPackage("helloworld")
        .setOptions(
            FileOptions.newBuilder().setJavaPackage("org.example.helloworld").setJavaMultipleFiles(true))
        .build();
  }

  private static FileDescriptorProto fileWithoutJavaPackage() {
    return FileDescriptorProto.newBuilder()
        .setName("helloworld.proto")
        .setPackage("helloworld")
        .setOptions(FileOptions.newBuilder().setJavaMultipleFiles(true))
        .build();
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
    ClassName name = JavaNames.messageClassName(fileWithJavaPackage(), ".helloworld.HelloRequest");
    assertEquals(ClassName.get("org.example.helloworld", "HelloRequest"), name);
  }

  @Test
  void messageClassName_throwsWhenMultipleFilesNotSet() {
    FileDescriptorProto file =
        FileDescriptorProto.newBuilder()
            .setName("helloworld.proto")
            .setPackage("helloworld")
            .setOptions(FileOptions.newBuilder().setJavaPackage("org.example.helloworld"))
            .build();
    assertThrows(
        IllegalArgumentException.class,
        () -> JavaNames.messageClassName(file, ".helloworld.HelloRequest"));
  }

  @Test
  void messageClassName_throwsForDifferentPackage() {
    assertThrows(
        IllegalArgumentException.class,
        () -> JavaNames.messageClassName(fileWithJavaPackage(), ".other.HelloRequest"));
  }

  @Test
  void messageClassName_throwsForNestedType() {
    assertThrows(
        IllegalArgumentException.class,
        () -> JavaNames.messageClassName(fileWithJavaPackage(), ".helloworld.Outer.Inner"));
  }

  @Test
  void serviceImplBaseClassName_buildsNestedClassName() {
    ClassName name = JavaNames.serviceImplBaseClassName(fileWithJavaPackage(), "Greeter");
    assertEquals(
        ClassName.get("org.example.helloworld", "GreeterGrpc").nestedClass("GreeterImplBase"), name);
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
