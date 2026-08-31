package grpcvt.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.DescriptorProtos.FileOptions;
import com.google.protobuf.DescriptorProtos.MethodDescriptorProto;
import com.google.protobuf.DescriptorProtos.ServiceDescriptorProto;
import com.google.protobuf.compiler.PluginProtos.CodeGeneratorRequest;
import com.google.protobuf.compiler.PluginProtos.CodeGeneratorResponse;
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
        .setOptions(FileOptions.newBuilder().setJavaPackage("helloworld").setJavaMultipleFiles(true))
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
  void buildResponse_throwsForUnknownFileToGenerate() {
    CodeGeneratorRequest request =
        CodeGeneratorRequest.newBuilder().addFileToGenerate("missing.proto").build();

    assertThrows(IllegalArgumentException.class, () -> Main.buildResponse(request));
  }
}
