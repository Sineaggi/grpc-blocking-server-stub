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
import com.google.protobuf.Descriptors.FileDescriptor;
import com.squareup.javapoet.JavaFile;
import java.util.List;
import org.junit.jupiter.api.Test;

class ServiceCodeGeneratorTest {

  private static FileDescriptor greeterFile() {
    MethodDescriptorProto sayHello =
        MethodDescriptorProto.newBuilder()
            .setName("SayHello")
            .setInputType(".helloworld.HelloRequest")
            .setOutputType(".helloworld.HelloReply")
            .build();
    ServiceDescriptorProto greeter =
        ServiceDescriptorProto.newBuilder().setName("Greeter").addMethod(sayHello).build();
    FileDescriptorProto proto =
        FileDescriptorProto.newBuilder()
            .setName("helloworld.proto")
            .setPackage("helloworld")
            .setOptions(
                FileOptions.newBuilder().setJavaPackage("helloworld").setJavaMultipleFiles(true))
            .addMessageType(DescriptorProto.newBuilder().setName("HelloRequest"))
            .addMessageType(DescriptorProto.newBuilder().setName("HelloReply"))
            .addService(greeter)
            .build();
    return TestDescriptors.link(proto);
  }

  private static FileDescriptor routeGuideFile() {
    MethodDescriptorProto listFeatures =
        MethodDescriptorProto.newBuilder()
            .setName("ListFeatures")
            .setInputType(".routeguide.Rectangle")
            .setOutputType(".routeguide.Feature")
            .setServerStreaming(true)
            .build();
    ServiceDescriptorProto routeGuide =
        ServiceDescriptorProto.newBuilder().setName("RouteGuide").addMethod(listFeatures).build();
    FileDescriptorProto proto =
        FileDescriptorProto.newBuilder()
            .setName("route_guide.proto")
            .setPackage("routeguide")
            .setOptions(
                FileOptions.newBuilder().setJavaPackage("routeguide").setJavaMultipleFiles(true))
            .addMessageType(DescriptorProto.newBuilder().setName("Rectangle"))
            .addMessageType(DescriptorProto.newBuilder().setName("Feature"))
            .addService(routeGuide)
            .build();
    return TestDescriptors.link(proto);
  }

  @Test
  void generate_defaultOptions_marksClassNullMarkedAndGrpcGenerated() {
    String source = new ServiceCodeGenerator().generate(greeterFile()).get(0).toString();

    assertTrue(source.contains("import org.jspecify.annotations.NullMarked;"), source);
    assertTrue(source.contains("import io.grpc.stub.annotations.GrpcGenerated;"), source);
    assertTrue(
        source.contains("@NullMarked\n@GrpcGenerated\npublic final class GreeterBlockingGrpc"),
        source);
  }

  @Test
  void generate_generatedMarker_isOnNestedImplBaseToo() {
    // Every generated method body lives in the nested ImplBase, which is its own class file.
    // Coverage tools (JaCoCo) only look at the annotations of the class being analyzed, so the
    // marker on the outer wrapper alone would exclude nothing that matters.
    String source = new ServiceCodeGenerator().generate(greeterFile()).get(0).toString();

    assertTrue(source.contains("@GrpcGenerated\n  public"), source);
    assertEquals(2, source.split("@GrpcGenerated").length - 1, source);
  }

  @Test
  void generate_nullnessNone_omitsNullMarked() {
    String source =
        new ServiceCodeGenerator(GeneratorOptions.parse("nullness=none"))
            .generate(greeterFile())
            .get(0)
            .toString();

    assertFalse(source.contains("NullMarked"), source);
    assertTrue(source.contains("@GrpcGenerated\npublic final class GreeterBlockingGrpc"), source);
  }

  @Test
  void generate_generatedProtobuf_usesProtobufGeneratedAnnotation() {
    String source =
        new ServiceCodeGenerator(GeneratorOptions.parse("generated=protobuf"))
            .generate(greeterFile())
            .get(0)
            .toString();

    assertTrue(source.contains("import com.google.protobuf.Generated;"), source);
    assertTrue(
        source.contains("@NullMarked\n@Generated\npublic final class GreeterBlockingGrpc"), source);
    assertFalse(source.contains("GrpcGenerated"), source);
  }

  @Test
  void generate_generatedNone_omitsGeneratedAnnotation() {
    String source =
        new ServiceCodeGenerator(GeneratorOptions.parse("generated=none"))
            .generate(greeterFile())
            .get(0)
            .toString();

    assertFalse(source.contains("Generated"), source);
    assertTrue(source.contains("@NullMarked\npublic final class GreeterBlockingGrpc"), source);
  }

  @Test
  void generate_allAnnotationsOff_leavesClassUnannotated() {
    String source =
        new ServiceCodeGenerator(GeneratorOptions.parse("nullness=none,generated=none"))
            .generate(greeterFile())
            .get(0)
            .toString();

    assertTrue(source.contains("\n\npublic final class GreeterBlockingGrpc"), source);
  }

  @Test
  void generate_producesOneJavaFilePerService() {
    List<JavaFile> files = new ServiceCodeGenerator().generate(greeterFile());
    assertEquals(1, files.size());
  }

  @Test
  void generate_unaryMethod_hasBlockingOverrideAndDefaultMethod() {
    JavaFile file = new ServiceCodeGenerator().generate(greeterFile()).get(0);
    String source = file.toString();

    assertTrue(source.contains("package helloworld;"), source);
    assertTrue(source.contains("class GreeterBlockingGrpc"), source);
    assertTrue(
        source.contains("class GreeterBlockingImplBase extends GreeterGrpc.GreeterImplBase"),
        source);
    assertTrue(
        source.contains(
            "public final void sayHello(HelloRequest request, StreamObserver<HelloReply> responseObserver)"),
        source);
    assertTrue(source.contains("dispatcher.dispatch(() -> {"), source);
    assertTrue(source.contains("responseObserver.onNext(sayHello(request));"), source);
    assertTrue(source.contains("responseObserver.onCompleted();"), source);
    assertTrue(source.contains("} catch (NotOverriddenException e) {"), source);
    assertTrue(
        source.contains(
            "ServerCalls.asyncUnimplementedUnaryCall(GreeterGrpc.getSayHelloMethod(), responseObserver);"),
        source);
    assertTrue(source.contains("} catch (CancellationException e) {"), source);
    assertTrue(
        source.contains(
            "responseObserver.onError(Status.CANCELLED.withCause(e).asRuntimeException());"),
        source);
    assertTrue(source.contains("} catch (InterruptedException e) {"), source);
    assertTrue(source.contains("Thread.currentThread().interrupt();"), source);
    assertTrue(source.contains("} catch (StatusException e) {"), source);
    assertTrue(source.contains("responseObserver.onError(e);"), source);
    assertTrue(source.contains("} catch (StatusRuntimeException e) {"), source);
    assertTrue(source.contains("} catch (RuntimeException e) {"), source);
    assertTrue(
        source.contains("responseObserver.onError(Status.fromThrowable(e).asRuntimeException());"),
        source);
    assertTrue(source.contains("} catch (Error e) {"), source);
    assertTrue(source.contains("throw e;"), source);
    assertFalse(source.contains("Status.INTERNAL"), source);
    assertTrue(source.contains("} catch (RejectedExecutionException e) {"), source);
    assertTrue(
        source.contains(
            "responseObserver.onError(Status.UNAVAILABLE.withCause(e).asRuntimeException());"),
        source);
    assertTrue(
        source.contains(
            "public HelloReply sayHello(HelloRequest request) throws StatusException,"
                + " InterruptedException {"),
        source);
    assertTrue(source.contains("throw NotOverriddenException.INSTANCE;"), source);
    assertFalse(source.contains("abstract HelloReply sayHello"), source);
    assertTrue(source.contains("private final BlockingCallDispatcher dispatcher;"), source);
    assertTrue(source.contains("protected GreeterBlockingImplBase(Executor executor) {"), source);
    assertFalse(source.contains("ThreadFactory"), source);
  }

  @Test
  void generate_serverStreamingMethod_bridgeCallsWriterOverload() {
    JavaFile file = new ServiceCodeGenerator().generate(routeGuideFile()).get(0);
    String source = file.toString();

    assertTrue(
        source.contains(
            "public final void listFeatures(Rectangle request, StreamObserver<Feature> responseObserver)"),
        source);
    assertTrue(
        source.contains(
            "BlockingResponseWriter<Feature> writer = new BlockingResponseWriter<>(responseObserver);"),
        source);
    assertTrue(source.contains("listFeatures(request, writer);"), source);
    assertTrue(source.contains("responseObserver.onCompleted();"), source);
    assertTrue(source.contains("} catch (NotOverriddenException e) {"), source);
    assertTrue(
        source.contains(
            "ServerCalls.asyncUnimplementedUnaryCall(RouteGuideGrpc.getListFeaturesMethod(), responseObserver);"),
        source);
    assertTrue(source.contains("} catch (CancellationException e) {"), source);
    assertTrue(
        source.contains(
            "responseObserver.onError(Status.CANCELLED.withCause(e).asRuntimeException());"),
        source);
    assertTrue(source.contains("} catch (InterruptedException e) {"), source);
    assertTrue(source.contains("Thread.currentThread().interrupt();"), source);
    assertTrue(source.contains("} catch (StatusException e) {"), source);
    assertTrue(source.contains("} catch (StatusRuntimeException e) {"), source);
    assertTrue(source.contains("} catch (RuntimeException e) {"), source);
    assertTrue(
        source.contains("responseObserver.onError(Status.fromThrowable(e).asRuntimeException());"),
        source);
    assertTrue(source.contains("} catch (Error e) {"), source);
    assertTrue(source.contains("throw e;"), source);
    assertFalse(source.contains("Status.INTERNAL"), source);
    assertTrue(source.contains("} catch (RejectedExecutionException e) {"), source);
    assertTrue(
        source.contains(
            "responseObserver.onError(Status.UNAVAILABLE.withCause(e).asRuntimeException());"),
        source);
  }

  @Test
  void generate_serverStreamingMethod_hasIteratorAndWriterOverloads() {
    JavaFile file = new ServiceCodeGenerator().generate(routeGuideFile()).get(0);
    String source = file.toString();

    assertTrue(
        source.contains(
            "public Iterator<Feature> listFeatures(Rectangle request) throws StatusException,\n"
                + "        InterruptedException {"),
        source);
    assertFalse(source.contains("abstract Iterator<Feature> listFeatures"), source);
    assertTrue(
        source.contains(
            "public void listFeatures(Rectangle request, BlockingResponseWriter<Feature> writer) throws\n"
                + "        StatusException, InterruptedException {"),
        source);
    assertTrue(source.contains("Iterator<Feature> it = listFeatures(request);"), source);
    assertTrue(source.contains("while (it.hasNext()) {"), source);
    // A false write() means the call was canceled: stop pulling from the iterator.
    assertTrue(
        source.contains(
            "if (!writer.write(it.next())) {\n          return;\n        }\n      }"),
        source);
    assertTrue(source.contains("throw NotOverriddenException.INSTANCE;"), source);
  }

  @Test
  void generate_clientStreamingMethod_getsBlockingOverride() {
    MethodDescriptorProto recordRoute =
        MethodDescriptorProto.newBuilder()
            .setName("RecordRoute")
            .setInputType(".routeguide.Point")
            .setOutputType(".routeguide.RouteSummary")
            .setClientStreaming(true)
            .build();
    ServiceDescriptorProto routeGuide =
        ServiceDescriptorProto.newBuilder().setName("RouteGuide").addMethod(recordRoute).build();
    FileDescriptorProto proto =
        FileDescriptorProto.newBuilder()
            .setName("route_guide.proto")
            .setPackage("routeguide")
            .setOptions(
                FileOptions.newBuilder().setJavaPackage("routeguide").setJavaMultipleFiles(true))
            .addMessageType(DescriptorProto.newBuilder().setName("Point"))
            .addMessageType(DescriptorProto.newBuilder().setName("RouteSummary"))
            .addService(routeGuide)
            .build();
    FileDescriptor file = TestDescriptors.link(proto);

    String source = new ServiceCodeGenerator().generate(file).get(0).toString();

    assertTrue(
        source.contains(
            "public final StreamObserver<Point> recordRoute(StreamObserver<RouteSummary> responseObserver)"),
        source);
    assertTrue(
        source.contains(
            "BlockingServerCall<Point, RouteSummary> call = new BlockingServerCall<>(responseObserver);"),
        source);
    assertTrue(source.contains("dispatcher.dispatch(() -> {"), source);
    assertTrue(source.contains("responseObserver.onNext(recordRoute(call));"), source);
    assertTrue(source.contains("responseObserver.onCompleted();"), source);
    assertTrue(source.contains("} catch (CancellationException e) {"), source);
    assertTrue(
        source.contains(
            "responseObserver.onError(Status.CANCELLED.withCause(e).asRuntimeException());"),
        source);
    assertTrue(source.contains("} catch (InterruptedException e) {"), source);
    assertTrue(source.contains("Thread.currentThread().interrupt();"), source);
    assertTrue(source.contains("} catch (StatusException e) {"), source);
    assertTrue(source.contains("responseObserver.onError(e);"), source);
    assertTrue(source.contains("} catch (StatusRuntimeException e) {"), source);
    assertTrue(source.contains("} catch (RuntimeException e) {"), source);
    assertTrue(
        source.contains("responseObserver.onError(Status.fromThrowable(e).asRuntimeException());"),
        source);
    assertTrue(source.contains("} catch (Error e) {"), source);
    assertTrue(source.contains("throw e;"), source);
    assertFalse(source.contains("Status.INTERNAL"), source);
    assertTrue(source.contains("} catch (RejectedExecutionException e) {"), source);
    assertTrue(
        source.contains(
            "responseObserver.onError(Status.UNAVAILABLE.withCause(e).asRuntimeException());"),
        source);
    assertTrue(source.contains("return call;"), source);
    assertTrue(source.contains("} catch (NotOverriddenException e) {"), source);
    assertTrue(
        source.contains(
            "ServerCalls.asyncUnimplementedUnaryCall(RouteGuideGrpc.getRecordRouteMethod(), responseObserver);"),
        source);
    assertTrue(
        source.contains(
            "public RouteSummary recordRoute(BlockingServerCall<Point, ?> call) throws"
                + " StatusException,\n        InterruptedException {"),
        source);
    assertTrue(source.contains("throw NotOverriddenException.INSTANCE;"), source);
    assertFalse(source.contains("abstract RouteSummary recordRoute"), source);
    assertTrue(source.contains("private final BlockingCallDispatcher dispatcher;"), source);
    assertFalse(source.contains("protected RouteGuideBlockingImplBase() {"), source);
    assertFalse(source.contains("Thread.ofVirtual()"), source);
    assertTrue(source.contains("protected RouteGuideBlockingImplBase(Executor executor) {"), source);
    assertTrue(source.contains("this.dispatcher = new BlockingCallDispatcher(executor);"), source);
    assertFalse(source.contains("ThreadFactory"), source);
  }

  @Test
  void generate_bidiStreamingMethod_getsBlockingOverride() {
    MethodDescriptorProto routeChat =
        MethodDescriptorProto.newBuilder()
            .setName("RouteChat")
            .setInputType(".routeguide.RouteNote")
            .setOutputType(".routeguide.RouteNote")
            .setClientStreaming(true)
            .setServerStreaming(true)
            .build();
    ServiceDescriptorProto routeGuide =
        ServiceDescriptorProto.newBuilder().setName("RouteGuide").addMethod(routeChat).build();
    FileDescriptorProto proto =
        FileDescriptorProto.newBuilder()
            .setName("route_guide.proto")
            .setPackage("routeguide")
            .setOptions(
                FileOptions.newBuilder().setJavaPackage("routeguide").setJavaMultipleFiles(true))
            .addMessageType(DescriptorProto.newBuilder().setName("RouteNote"))
            .addService(routeGuide)
            .build();
    FileDescriptor file = TestDescriptors.link(proto);

    String source = new ServiceCodeGenerator().generate(file).get(0).toString();

    assertTrue(
        source.contains(
            "public final StreamObserver<RouteNote> routeChat(StreamObserver<RouteNote> responseObserver)"),
        source);
    assertTrue(
        source.contains(
            "BlockingServerCall<RouteNote, RouteNote> call = new BlockingServerCall<>(responseObserver);"),
        source);
    assertTrue(source.contains("dispatcher.dispatch(() -> {"), source);
    assertTrue(source.contains("routeChat(call);"), source);
    assertTrue(source.contains("responseObserver.onCompleted();"), source);
    assertTrue(source.contains("} catch (NotOverriddenException e) {"), source);
    assertTrue(
        source.contains(
            "ServerCalls.asyncUnimplementedUnaryCall(RouteGuideGrpc.getRouteChatMethod(), responseObserver);"),
        source);
    assertTrue(source.contains("} catch (CancellationException e) {"), source);
    assertTrue(
        source.contains(
            "responseObserver.onError(Status.CANCELLED.withCause(e).asRuntimeException());"),
        source);
    assertTrue(source.contains("} catch (InterruptedException e) {"), source);
    assertTrue(source.contains("Thread.currentThread().interrupt();"), source);
    assertTrue(source.contains("} catch (StatusException e) {"), source);
    assertTrue(source.contains("} catch (StatusRuntimeException e) {"), source);
    assertTrue(source.contains("} catch (RuntimeException e) {"), source);
    assertTrue(
        source.contains("responseObserver.onError(Status.fromThrowable(e).asRuntimeException());"),
        source);
    assertTrue(source.contains("} catch (Error e) {"), source);
    assertTrue(source.contains("throw e;"), source);
    assertFalse(source.contains("Status.INTERNAL"), source);
    assertTrue(source.contains("} catch (RejectedExecutionException e) {"), source);
    assertTrue(
        source.contains(
            "responseObserver.onError(Status.UNAVAILABLE.withCause(e).asRuntimeException());"),
        source);
    assertTrue(source.contains("return call;"), source);
    assertTrue(
        source.contains(
            "public void routeChat(BlockingServerCall<RouteNote, RouteNote> call) throws"
                + " StatusException,\n        InterruptedException {"),
        source);
    assertTrue(source.contains("throw NotOverriddenException.INSTANCE;"), source);
    assertFalse(source.contains("abstract void routeChat"), source);
  }

  @Test
  void generate_serviceWithoutClientStreamingMethods_stillGetsADispatcher() {
    // Unary and server-streaming methods dispatch onto the executor too (not just
    // client-streaming/bidi), to keep blocking work off grpc's own call-handling executor.
    String unarySource = new ServiceCodeGenerator().generate(greeterFile()).get(0).toString();
    assertTrue(unarySource.contains("BlockingCallDispatcher"), unarySource);
    assertTrue(unarySource.contains("dispatcher.dispatch(() -> {"), unarySource);

    String serverStreamingSource =
        new ServiceCodeGenerator().generate(routeGuideFile()).get(0).toString();
    assertTrue(serverStreamingSource.contains("BlockingCallDispatcher"), serverStreamingSource);
    assertTrue(serverStreamingSource.contains("dispatcher.dispatch(() -> {"), serverStreamingSource);
  }

  @Test
  void generate_reservedWordMethodName_doesNotCrash() {
    MethodDescriptorProto classMethod =
        MethodDescriptorProto.newBuilder()
            .setName("Class")
            .setInputType(".helloworld.HelloRequest")
            .setOutputType(".helloworld.HelloReply")
            .build();
    ServiceDescriptorProto greeter =
        ServiceDescriptorProto.newBuilder().setName("Greeter").addMethod(classMethod).build();
    FileDescriptorProto proto =
        FileDescriptorProto.newBuilder()
            .setName("helloworld.proto")
            .setPackage("helloworld")
            .setOptions(
                FileOptions.newBuilder().setJavaPackage("helloworld").setJavaMultipleFiles(true))
            .addMessageType(DescriptorProto.newBuilder().setName("HelloRequest"))
            .addMessageType(DescriptorProto.newBuilder().setName("HelloReply"))
            .addService(greeter)
            .build();
    FileDescriptor file = TestDescriptors.link(proto);

    String source = new ServiceCodeGenerator().generate(file).get(0).toString();

    assertTrue(source.contains("class_(HelloRequest request)"), source);
  }

  @Test
  void generate_multipleServicesInOneFile_produceOneJavaFileEach() {
    ServiceDescriptorProto serviceA =
        ServiceDescriptorProto.newBuilder().setName("ServiceA").build();
    ServiceDescriptorProto serviceB =
        ServiceDescriptorProto.newBuilder().setName("ServiceB").build();
    FileDescriptorProto proto =
        FileDescriptorProto.newBuilder()
            .setName("two.proto")
            .setPackage("two")
            .setOptions(FileOptions.newBuilder().setJavaPackage("two").setJavaMultipleFiles(true))
            .addService(serviceA)
            .addService(serviceB)
            .build();
    FileDescriptor file = TestDescriptors.link(proto);

    List<JavaFile> files = new ServiceCodeGenerator().generate(file);

    assertEquals(2, files.size());
    assertTrue(
        files.get(0).toString().contains("class ServiceABlockingGrpc"), files.get(0).toString());
    assertTrue(
        files.get(1).toString().contains("class ServiceBBlockingGrpc"), files.get(1).toString());
  }

  @Test
  void generate_resolvesCrossPackageMessage() {
    FileDescriptorProto barProto =
        FileDescriptorProto.newBuilder()
            .setName("bar.proto")
            .setPackage("foo.bar")
            .setOptions(
                FileOptions.newBuilder().setJavaPackage("foo.bar").setJavaMultipleFiles(true))
            .addMessageType(DescriptorProto.newBuilder().setName("Req"))
            .addMessageType(DescriptorProto.newBuilder().setName("Resp"))
            .build();
    FileDescriptor barFile = TestDescriptors.link(barProto);

    MethodDescriptorProto doThing =
        MethodDescriptorProto.newBuilder()
            .setName("DoThing")
            .setInputType(".foo.bar.Req")
            .setOutputType(".foo.bar.Resp")
            .build();
    ServiceDescriptorProto fooService =
        ServiceDescriptorProto.newBuilder().setName("FooService").addMethod(doThing).build();
    FileDescriptorProto fooProto =
        FileDescriptorProto.newBuilder()
            .setName("foo.proto")
            .setPackage("foo")
            .addDependency("bar.proto")
            .setOptions(FileOptions.newBuilder().setJavaPackage("foo").setJavaMultipleFiles(true))
            .addService(fooService)
            .build();
    FileDescriptor fooFile = TestDescriptors.link(fooProto, barFile);

    String source = new ServiceCodeGenerator().generate(fooFile).get(0).toString();

    assertTrue(source.contains("import foo.bar.Req;"), source);
    assertTrue(source.contains("import foo.bar.Resp;"), source);
    assertTrue(
        source.contains(
            "public final void doThing(Req request, StreamObserver<Resp> responseObserver)"),
        source);
  }

  @Test
  void generate_throwsWhenMessageOwnFileHasMultipleFilesDisabled() {
    FileDescriptorProto commonProto =
        FileDescriptorProto.newBuilder()
            .setName("common.proto")
            .setPackage("helloworld")
            .setOptions(
                FileOptions.newBuilder()
                    .setJavaPackage("helloworld.common")
                    .setJavaMultipleFiles(false))
            .addMessageType(DescriptorProto.newBuilder().setName("HelloRequest"))
            .addMessageType(DescriptorProto.newBuilder().setName("HelloReply"))
            .build();
    FileDescriptor commonFile = TestDescriptors.link(commonProto);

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
    FileDescriptor serviceFile = TestDescriptors.link(serviceProto, commonFile);

    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class,
            () -> new ServiceCodeGenerator().generate(serviceFile));

    assertTrue(e.getMessage().contains("common.proto"), e.getMessage());
  }
}
