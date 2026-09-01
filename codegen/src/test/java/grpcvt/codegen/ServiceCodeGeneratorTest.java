package grpcvt.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.DescriptorProtos.FileOptions;
import com.google.protobuf.DescriptorProtos.MethodDescriptorProto;
import com.google.protobuf.DescriptorProtos.ServiceDescriptorProto;
import com.squareup.javapoet.JavaFile;
import java.util.List;
import org.junit.jupiter.api.Test;

class ServiceCodeGeneratorTest {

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

  private static FileDescriptorProto routeGuideFile() {
    MethodDescriptorProto listFeatures =
        MethodDescriptorProto.newBuilder()
            .setName("ListFeatures")
            .setInputType(".routeguide.Rectangle")
            .setOutputType(".routeguide.Feature")
            .setServerStreaming(true)
            .build();
    ServiceDescriptorProto routeGuide =
        ServiceDescriptorProto.newBuilder().setName("RouteGuide").addMethod(listFeatures).build();
    return FileDescriptorProto.newBuilder()
        .setName("route_guide.proto")
        .setPackage("routeguide")
        .setOptions(FileOptions.newBuilder().setJavaPackage("routeguide").setJavaMultipleFiles(true))
        .addService(routeGuide)
        .build();
  }

  @Test
  void generate_producesOneJavaFilePerService() {
    List<JavaFile> files = new ServiceCodeGenerator().generate(greeterFile());
    assertEquals(1, files.size());
  }

  @Test
  void generate_unaryMethod_hasBlockingOverrideAndAbstractMethod() {
    JavaFile file = new ServiceCodeGenerator().generate(greeterFile()).get(0);
    String source = file.toString();

    assertTrue(source.contains("package helloworld;"), source);
    assertTrue(source.contains("class GreeterBlockingGrpc"), source);
    assertTrue(source.contains("class GreeterBlockingImplBase extends GreeterGrpc.GreeterImplBase"), source);
    assertTrue(
        source.contains(
            "public final void sayHello(HelloRequest request, StreamObserver<HelloReply> responseObserver)"),
        source);
    assertTrue(source.contains("responseObserver.onNext(sayHello(request));"), source);
    assertTrue(source.contains("responseObserver.onCompleted();"), source);
    assertTrue(source.contains("} catch (StatusException e) {"), source);
    assertTrue(source.contains("responseObserver.onError(e);"), source);
    assertTrue(source.contains("} catch (RuntimeException e) {"), source);
    assertTrue(
        source.contains("responseObserver.onError(Status.INTERNAL.withCause(e).asRuntimeException());"),
        source);
    assertTrue(
        source.contains("public abstract HelloReply sayHello(HelloRequest request) throws StatusException;"),
        source);
  }

  @Test
  void generate_serverStreamingMethod_returnsBlockingIterator() {
    JavaFile file = new ServiceCodeGenerator().generate(routeGuideFile()).get(0);
    String source = file.toString();

    assertTrue(
        source.contains(
            "public final void listFeatures(Rectangle request, StreamObserver<Feature> responseObserver)"),
        source);
    assertTrue(source.contains("Iterator<Feature> it = listFeatures(request);"), source);
    assertTrue(source.contains("while (it.hasNext()) {"), source);
    assertTrue(source.contains("responseObserver.onNext(it.next());"), source);
    assertTrue(
        source.contains(
            "public abstract Iterator<Feature> listFeatures(Rectangle request) throws StatusException;"),
        source);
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
    FileDescriptorProto file =
        FileDescriptorProto.newBuilder()
            .setName("route_guide.proto")
            .setPackage("routeguide")
            .setOptions(FileOptions.newBuilder().setJavaPackage("routeguide").setJavaMultipleFiles(true))
            .addService(routeGuide)
            .build();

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
    assertTrue(source.contains("} catch (StatusException e) {"), source);
    assertTrue(source.contains("responseObserver.onError(e);"), source);
    assertTrue(source.contains("} catch (RuntimeException e) {"), source);
    assertTrue(
        source.contains("responseObserver.onError(Status.INTERNAL.withCause(e).asRuntimeException());"),
        source);
    assertTrue(source.contains("} catch (RejectedExecutionException e) {"), source);
    assertTrue(
        source.contains(
            "responseObserver.onError(Status.UNAVAILABLE.withCause(e).asRuntimeException());"),
        source);
    assertTrue(source.contains("return call;"), source);
    assertTrue(
        source.contains(
            "public abstract RouteSummary recordRoute(BlockingServerCall<Point, RouteSummary> call) throws\n        StatusException;"),
        source);
    assertTrue(source.contains("private final BlockingCallDispatcher dispatcher;"), source);
    assertTrue(source.contains("protected RouteGuideBlockingImplBase() {"), source);
    assertTrue(source.contains("this(Thread.ofVirtual().factory());"), source);
    assertTrue(
        source.contains("protected RouteGuideBlockingImplBase(ThreadFactory threadFactory) {"), source);
    assertTrue(
        source.contains("this.dispatcher = new BlockingCallDispatcher(threadFactory);"), source);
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
    FileDescriptorProto file =
        FileDescriptorProto.newBuilder()
            .setName("route_guide.proto")
            .setPackage("routeguide")
            .setOptions(FileOptions.newBuilder().setJavaPackage("routeguide").setJavaMultipleFiles(true))
            .addService(routeGuide)
            .build();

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
    assertTrue(source.contains("} catch (RejectedExecutionException e) {"), source);
    assertTrue(
        source.contains(
            "responseObserver.onError(Status.UNAVAILABLE.withCause(e).asRuntimeException());"),
        source);
    assertTrue(source.contains("return call;"), source);
    assertTrue(
        source.contains(
            "public abstract void routeChat(BlockingServerCall<RouteNote, RouteNote> call) throws\n        StatusException;"),
        source);
  }

  @Test
  void generate_serviceWithoutClientStreamingMethods_hasNoDispatcher() {
    String unarySource = new ServiceCodeGenerator().generate(greeterFile()).get(0).toString();
    assertFalse(unarySource.contains("BlockingCallDispatcher"), unarySource);
    assertFalse(unarySource.contains("dispatcher"), unarySource);

    String serverStreamingSource =
        new ServiceCodeGenerator().generate(routeGuideFile()).get(0).toString();
    assertFalse(serverStreamingSource.contains("BlockingCallDispatcher"), serverStreamingSource);
    assertFalse(serverStreamingSource.contains("dispatcher"), serverStreamingSource);
  }

  @Test
  void generate_multipleServicesInOneFile_produceOneJavaFileEach() {
    ServiceDescriptorProto serviceA = ServiceDescriptorProto.newBuilder().setName("ServiceA").build();
    ServiceDescriptorProto serviceB = ServiceDescriptorProto.newBuilder().setName("ServiceB").build();
    FileDescriptorProto file =
        FileDescriptorProto.newBuilder()
            .setName("two.proto")
            .setPackage("two")
            .setOptions(FileOptions.newBuilder().setJavaPackage("two").setJavaMultipleFiles(true))
            .addService(serviceA)
            .addService(serviceB)
            .build();

    List<JavaFile> files = new ServiceCodeGenerator().generate(file);

    assertEquals(2, files.size());
    assertTrue(files.get(0).toString().contains("class ServiceABlockingGrpc"), files.get(0).toString());
    assertTrue(files.get(1).toString().contains("class ServiceBBlockingGrpc"), files.get(1).toString());
  }
}
