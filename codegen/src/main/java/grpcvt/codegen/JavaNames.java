package grpcvt.codegen;

import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.squareup.javapoet.ClassName;

final class JavaNames {

  private JavaNames() {}

  static String javaPackage(FileDescriptorProto file) {
    return file.getOptions().hasJavaPackage()
        ? file.getOptions().getJavaPackage()
        : file.getPackage();
  }

  static ClassName messageClassName(FileDescriptorProto file, String protoTypeName) {
    if (!file.getOptions().getJavaMultipleFiles()) {
      throw new IllegalArgumentException(
          "grpc-vt requires 'option java_multiple_files = true;' in " + file.getName());
    }
    String protoPackage = file.getPackage();
    String expectedPrefix = protoPackage.isEmpty() ? "." : "." + protoPackage + ".";
    if (!protoTypeName.startsWith(expectedPrefix)) {
      throw new IllegalArgumentException(
          "grpc-vt only supports request/response messages declared in the same file as the "
              + "service; "
              + protoTypeName
              + " is not in package "
              + protoPackage);
    }
    String simpleName = protoTypeName.substring(expectedPrefix.length());
    if (simpleName.contains(".")) {
      throw new IllegalArgumentException(
          "grpc-vt does not support nested message types; " + protoTypeName);
    }
    return ClassName.get(javaPackage(file), simpleName);
  }

  static ClassName serviceImplBaseClassName(FileDescriptorProto file, String serviceName) {
    return ClassName.get(javaPackage(file), serviceName + "Grpc").nestedClass(serviceName + "ImplBase");
  }

  static ClassName blockingGrpcClassName(FileDescriptorProto file, String serviceName) {
    return ClassName.get(javaPackage(file), serviceName + "BlockingGrpc");
  }

  static String methodJavaName(String protoMethodName) {
    char[] chars = protoMethodName.toCharArray();
    chars[0] = Character.toLowerCase(chars[0]);
    return new String(chars);
  }
}
