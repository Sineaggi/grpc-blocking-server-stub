package grpcvt.codegen;

import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.compiler.PluginProtos.CodeGeneratorRequest;
import com.google.protobuf.compiler.PluginProtos.CodeGeneratorResponse;
import com.squareup.javapoet.JavaFile;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

public final class Main {

  private Main() {}

  public static void main(String[] args) throws IOException {
    byte[] input = System.in.readAllBytes();
    CodeGeneratorRequest request = CodeGeneratorRequest.parseFrom(input);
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
    Map<String, FileDescriptorProto> filesByName = new LinkedHashMap<>();
    for (FileDescriptorProto file : request.getProtoFileList()) {
      filesByName.put(file.getName(), file);
    }

    ServiceCodeGenerator generator = new ServiceCodeGenerator();
    CodeGeneratorResponse.Builder response =
        CodeGeneratorResponse.newBuilder()
            .setSupportedFeatures(CodeGeneratorResponse.Feature.FEATURE_PROTO3_OPTIONAL.getNumber());

    for (String toGenerate : request.getFileToGenerateList()) {
      FileDescriptorProto file = filesByName.get(toGenerate);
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
