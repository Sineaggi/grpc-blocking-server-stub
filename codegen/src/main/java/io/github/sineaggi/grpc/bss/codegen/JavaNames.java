package io.github.sineaggi.grpc.bss.codegen;

import com.google.protobuf.Descriptors;
import com.squareup.javapoet.ClassName;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

final class JavaNames {

  private static final Set<String> RESERVED =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "abstract",
                  "assert",
                  "boolean",
                  "break",
                  "byte",
                  "case",
                  "catch",
                  "char",
                  "class",
                  "const",
                  "continue",
                  "default",
                  "do",
                  "double",
                  "else",
                  "enum",
                  "extends",
                  "final",
                  "finally",
                  "float",
                  "for",
                  "goto",
                  "if",
                  "implements",
                  "import",
                  "instanceof",
                  "int",
                  "interface",
                  "long",
                  "native",
                  "new",
                  "package",
                  "private",
                  "protected",
                  "public",
                  "return",
                  "short",
                  "static",
                  "strictfp",
                  "super",
                  "switch",
                  "synchronized",
                  "this",
                  "throw",
                  "throws",
                  "transient",
                  "try",
                  "void",
                  "volatile",
                  "while",
                  "true",
                  "false",
                  "null")));

  private JavaNames() {}

  static String javaPackage(Descriptors.FileDescriptor file) {
    return file.getOptions().hasJavaPackage()
        ? file.getOptions().getJavaPackage()
        : file.getPackage();
  }

  static ClassName messageClassName(Descriptors.Descriptor messageType) {
    Descriptors.FileDescriptor messageFile = messageType.getFile();
    if (messageType.getContainingType() != null) {
      throw new IllegalArgumentException(
          "grpc-bss does not support nested message types; " + messageType.getFullName());
    }
    if (!messageFile.getOptions().getJavaMultipleFiles()) {
      throw new IllegalArgumentException(
          "grpc-bss requires 'option java_multiple_files = true;' in " + messageFile.getName());
    }
    return ClassName.get(javaPackage(messageFile), messageType.getName());
  }

  /** The class grpc-java's own plugin generates for a service: home of the method descriptors. */
  static ClassName serviceGrpcClassName(Descriptors.FileDescriptor file, String serviceName) {
    return ClassName.get(javaPackage(file), serviceName + "Grpc");
  }

  static ClassName blockingGrpcClassName(Descriptors.FileDescriptor file, String serviceName) {
    return ClassName.get(javaPackage(file), serviceName + "BlockingGrpc");
  }

  static String methodJavaName(String protoMethodName) {
    if (protoMethodName.isEmpty()) {
      throw new IllegalArgumentException("grpc-bss requires a non-empty RPC method name");
    }
    char[] chars = protoMethodName.toCharArray();
    chars[0] = Character.toLowerCase(chars[0]);
    String name = new String(chars);
    return RESERVED.contains(name) ? name + "_" : name;
  }
}
