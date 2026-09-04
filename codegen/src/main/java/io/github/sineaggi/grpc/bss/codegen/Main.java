package io.github.sineaggi.grpc.bss.codegen;

import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.Descriptors;
import com.google.protobuf.compiler.PluginProtos.CodeGeneratorRequest;
import com.google.protobuf.compiler.PluginProtos.CodeGeneratorResponse;
import com.squareup.javapoet.JavaFile;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

public final class Main {

  private Main() {}

  public static void main(String[] args) throws IOException {
    CodeGeneratorRequest request = CodeGeneratorRequest.parseFrom(System.in);
    CodeGeneratorResponse response;
    try {
      response = buildResponse(request);
    } catch (IllegalArgumentException e) {
      response = CodeGeneratorResponse.newBuilder().setError(e.getMessage()).build();
    }
    System.out.write(response.toByteArray());
    System.out.flush();
  }

  static CodeGeneratorResponse buildResponse(CodeGeneratorRequest request) {
    // protoc joins every --grpcbss_opt (or the "opt1,opt2:" prefix protobuf-gradle-plugin puts on
    // --grpcbss_out) into this one comma-separated string.
    GeneratorOptions options = GeneratorOptions.parse(request.getParameter());

    Map<String, Descriptors.FileDescriptor> filesByName = new LinkedHashMap<>();
    for (FileDescriptorProto protoFile : request.getProtoFileList()) {
      Descriptors.FileDescriptor[] dependencies =
          protoFile.getDependencyList().stream()
              .map(filesByName::get)
              .toArray(Descriptors.FileDescriptor[]::new);
      try {
        filesByName.put(
            protoFile.getName(), Descriptors.FileDescriptor.buildFrom(protoFile, dependencies));
      } catch (Descriptors.DescriptorValidationException e) {
        throw new IllegalArgumentException(
            "Invalid proto file " + protoFile.getName() + ": " + e.getMessage(), e);
      }
    }

    ServiceCodeGenerator generator = new ServiceCodeGenerator(options);
    CodeGeneratorResponse.Builder response =
        CodeGeneratorResponse.newBuilder()
            .setSupportedFeatures(
                CodeGeneratorResponse.Feature.FEATURE_PROTO3_OPTIONAL.getNumber());

    for (String toGenerate : request.getFileToGenerateList()) {
      Descriptors.FileDescriptor file = filesByName.get(toGenerate);
      if (file == null) {
        throw new IllegalArgumentException("Unknown file to generate: " + toGenerate);
      }
      for (JavaFile javaFile : generator.generate(file)) {
        String path =
            (javaFile.packageName.isEmpty() ? "" : javaFile.packageName.replace('.', '/') + "/")
                + javaFile.typeSpec.name
                + ".java";
        response.addFile(
            CodeGeneratorResponse.File.newBuilder().setName(path).setContent(javaFile.toString()));
      }
    }

    return response.build();
  }
}
