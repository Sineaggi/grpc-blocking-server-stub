package grpcvt.codegen;

import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.squareup.javapoet.ClassName;
import java.util.Set;

final class JavaNames {

  private static final Set<String> RESERVED =
      Set.of(
          "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
          "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
          "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
          "interface", "long", "native", "new", "package", "private", "protected", "public",
          "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
          "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false",
          "null");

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
    if (protoMethodName.isEmpty()) {
      throw new IllegalArgumentException("grpc-vt requires a non-empty RPC method name");
    }
    char[] chars = protoMethodName.toCharArray();
    chars[0] = Character.toLowerCase(chars[0]);
    String name = new String(chars);
    return RESERVED.contains(name) ? name + "_" : name;
  }
}
