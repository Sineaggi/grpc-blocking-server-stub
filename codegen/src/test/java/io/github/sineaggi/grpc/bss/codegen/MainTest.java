package io.github.sineaggi.grpc.bss.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.protobuf.DescriptorProtos.DescriptorProto;
import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.DescriptorProtos.FileOptions;
import com.google.protobuf.DescriptorProtos.MethodDescriptorProto;
import com.google.protobuf.DescriptorProtos.ServiceDescriptorProto;
import com.google.protobuf.compiler.PluginProtos.CodeGeneratorRequest;
import com.google.protobuf.compiler.PluginProtos.CodeGeneratorResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import org.junit.jupiter.api.Test;

class MainTest {

  private static FileDescriptorProto greeterFile() {
    MethodDescriptorProto sayHello =
        MethodDescriptorProto.newBuilder()
            .setName("SayHello")
            .setInputType(".helloworld.HelloRequest")
            .setOutputType(".helloworld.HelloReply")
            .build();
    ServiceDescriptorProto greeter =
        ServiceDescriptorProto.newBuilder().setName("Greeter").addMethod(sayHello).build();
    return FileDescriptorProto.newBuilder()
        .setName("helloworld.proto")
        .setPackage("helloworld")
        .setOptions(
            FileOptions.newBuilder().setJavaPackage("helloworld").setJavaMultipleFiles(true))
        .addMessageType(DescriptorProto.newBuilder().setName("HelloRequest"))
        .addMessageType(DescriptorProto.newBuilder().setName("HelloReply"))
        .addService(greeter)
        .build();
  }

  @Test
  void buildResponse_generatesOneFileForRequestedProto() {
    CodeGeneratorRequest request =
        CodeGeneratorRequest.newBuilder()
            .addFileToGenerate("helloworld.proto")
            .addProtoFile(greeterFile())
            .build();

    CodeGeneratorResponse response = Main.buildResponse(request);

    assertEquals(1, response.getFileCount());
    assertEquals("helloworld/GreeterBlockingGrpc.java", response.getFile(0).getName());
    assertTrue(response.getFile(0).getContent().contains("class GreeterBlockingGrpc"));
  }

  @Test
  void buildResponse_defaultParameter_emitsNullMarkedAndGrpcGenerated() {
    CodeGeneratorRequest request =
        CodeGeneratorRequest.newBuilder()
            .addFileToGenerate("helloworld.proto")
            .addProtoFile(greeterFile())
            .build();

    String content = Main.buildResponse(request).getFile(0).getContent();

    assertTrue(content.contains("@NullMarked"), content);
    assertTrue(content.contains("@GrpcGenerated"), content);
  }

  @Test
  void buildResponse_honorsParameterOptions() {
    CodeGeneratorRequest request =
        CodeGeneratorRequest.newBuilder()
            .setParameter("nullness=none,generated=protobuf")
            .addFileToGenerate("helloworld.proto")
            .addProtoFile(greeterFile())
            .build();

    String content = Main.buildResponse(request).getFile(0).getContent();

    assertFalse(content.contains("NullMarked"), content);
    assertTrue(content.contains("import com.google.protobuf.Generated;"), content);
  }

  @Test
  void main_reportsBadOptionAsErrorResponse() throws Exception {
    CodeGeneratorRequest request =
        CodeGeneratorRequest.newBuilder()
            .setParameter("nullness=maybe")
            .addFileToGenerate("helloworld.proto")
            .addProtoFile(greeterFile())
            .build();

    InputStream originalIn = System.in;
    PrintStream originalOut = System.out;
    ByteArrayOutputStream capturedOut = new ByteArrayOutputStream();
    try {
      System.setIn(new ByteArrayInputStream(request.toByteArray()));
      System.setOut(new PrintStream(capturedOut));

      Main.main(new String[0]);
    } finally {
      System.setIn(originalIn);
      System.setOut(originalOut);
    }

    CodeGeneratorResponse response = CodeGeneratorResponse.parseFrom(capturedOut.toByteArray());

    assertTrue(response.hasError());
    assertTrue(response.getError().contains("maybe"), response.getError());
    assertTrue(response.getError().contains("jspecify, none"), response.getError());
  }

  @Test
  void buildResponse_throwsForUnknownFileToGenerate() {
    CodeGeneratorRequest request =
        CodeGeneratorRequest.newBuilder().addFileToGenerate("missing.proto").build();

    assertThrows(IllegalArgumentException.class, () -> Main.buildResponse(request));
  }

  @Test
  void buildResponse_resolvesMessageDeclaredInDependencyFile() {
    FileDescriptorProto commonProto =
        FileDescriptorProto.newBuilder()
            .setName("common.proto")
            .setPackage("helloworld")
            .setOptions(
                FileOptions.newBuilder()
                    .setJavaPackage("helloworld.common")
                    .setJavaMultipleFiles(true))
            .addMessageType(DescriptorProto.newBuilder().setName("HelloRequest"))
            .addMessageType(DescriptorProto.newBuilder().setName("HelloReply"))
            .build();
    MethodDescriptorProto sayHello =
        MethodDescriptorProto.newBuilder()
            .setName("SayHello")
            .setInputType(".helloworld.HelloRequest")
            .setOutputType(".helloworld.HelloReply")
            .build();
    ServiceDescriptorProto greeter =
        ServiceDescriptorProto.newBuilder().setName("Greeter").addMethod(sayHello).build();
    FileDescriptorProto serviceProto =
        FileDescriptorProto.newBuilder()
            .setName("service.proto")
            .setPackage("helloworld")
            .addDependency("common.proto")
            .setOptions(
                FileOptions.newBuilder()
                    .setJavaPackage("helloworld.service")
                    .setJavaMultipleFiles(true))
            .addService(greeter)
            .build();
    CodeGeneratorRequest request =
        CodeGeneratorRequest.newBuilder()
            .addFileToGenerate("service.proto")
            .addProtoFile(commonProto)
            .addProtoFile(serviceProto)
            .build();

    CodeGeneratorResponse response = Main.buildResponse(request);

    assertEquals(1, response.getFileCount());
    assertTrue(
        response.getFile(0).getContent().contains("import helloworld.common.HelloRequest;"),
        response.getFile(0).getContent());
    assertTrue(
        response.getFile(0).getContent().contains("import helloworld.common.HelloReply;"),
        response.getFile(0).getContent());
  }

  @Test
  void main_writesErrorResponseInsteadOfThrowing() throws Exception {
    CodeGeneratorRequest request =
        CodeGeneratorRequest.newBuilder().addFileToGenerate("missing.proto").build();

    InputStream originalIn = System.in;
    PrintStream originalOut = System.out;
    ByteArrayOutputStream capturedOut = new ByteArrayOutputStream();
    try {
      System.setIn(new ByteArrayInputStream(request.toByteArray()));
      System.setOut(new PrintStream(capturedOut));

      Main.main(new String[0]);
    } finally {
      System.setIn(originalIn);
      System.setOut(originalOut);
    }

    CodeGeneratorResponse response = CodeGeneratorResponse.parseFrom(capturedOut.toByteArray());

    assertTrue(response.hasError());
    assertEquals("Unknown file to generate: missing.proto", response.getError());
  }
}
