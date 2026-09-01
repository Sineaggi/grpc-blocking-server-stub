package io.github.sineaggi.grpc.bss.codegen;

import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.Descriptors.DescriptorValidationException;
import com.google.protobuf.Descriptors.FileDescriptor;

final class TestDescriptors {

  private TestDescriptors() {}

  static FileDescriptor link(FileDescriptorProto file, FileDescriptor... dependencies) {
    try {
      return FileDescriptor.buildFrom(file, dependencies);
    } catch (DescriptorValidationException e) {
      throw new AssertionError("Invalid test fixture " + file.getName(), e);
    }
  }
}
