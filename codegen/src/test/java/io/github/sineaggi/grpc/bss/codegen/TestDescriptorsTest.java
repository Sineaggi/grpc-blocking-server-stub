package io.github.sineaggi.grpc.bss.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.protobuf.DescriptorProtos.DescriptorProto;
import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.Descriptors.FileDescriptor;
import org.junit.jupiter.api.Test;

class TestDescriptorsTest {

  @Test
  void link_buildsFileDescriptorForSelfContainedFile() {
    FileDescriptorProto file =
        FileDescriptorProto.newBuilder()
            .setName("simple.proto")
            .setPackage("simple")
            .addMessageType(DescriptorProto.newBuilder().setName("Widget"))
            .build();

    FileDescriptor linked = TestDescriptors.link(file);

    assertEquals("simple.Widget", linked.findMessageTypeByName("Widget").getFullName());
  }

  @Test
  void link_resolvesDependencyAcrossFiles() {
    FileDescriptorProto common =
        FileDescriptorProto.newBuilder()
            .setName("common.proto")
            .setPackage("shared")
            .addMessageType(DescriptorProto.newBuilder().setName("Id"))
            .build();
    FileDescriptor linkedCommon = TestDescriptors.link(common);

    FileDescriptorProto user =
        FileDescriptorProto.newBuilder()
            .setName("user.proto")
            .setPackage("shared")
            .addDependency("common.proto")
            .addMessageType(DescriptorProto.newBuilder().setName("User"))
            .build();

    FileDescriptor linkedUser = TestDescriptors.link(user, linkedCommon);

    assertEquals("shared.User", linkedUser.findMessageTypeByName("User").getFullName());
    assertEquals(1, linkedUser.getDependencies().size());
    assertEquals(
        "shared.Id",
        linkedUser.getDependencies().get(0).findMessageTypeByName("Id").getFullName());
  }
}
