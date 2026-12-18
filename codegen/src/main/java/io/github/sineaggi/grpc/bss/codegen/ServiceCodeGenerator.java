package io.github.sineaggi.grpc.bss.codegen;

import com.google.protobuf.Descriptors;
import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.FieldSpec;
import com.squareup.javapoet.JavaFile;
import com.squareup.javapoet.MethodSpec;
import com.squareup.javapoet.ParameterizedTypeName;
import com.squareup.javapoet.TypeName;
import com.squareup.javapoet.TypeSpec;
import com.squareup.javapoet.WildcardTypeName;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.Modifier;

public final class ServiceCodeGenerator {

  private static final ClassName STATUS = ClassName.get("io.grpc", "Status");
  private static final ClassName STATUS_EXCEPTION = ClassName.get("io.grpc", "StatusException");
  private static final ClassName STATUS_RUNTIME_EXCEPTION =
      ClassName.get("io.grpc", "StatusRuntimeException");
  private static final ClassName CANCELLATION_EXCEPTION =
      ClassName.get("java.util.concurrent", "CancellationException");
  private static final ClassName STREAM_OBSERVER = ClassName.get("io.grpc.stub", "StreamObserver");
  private static final ClassName ITERATOR = ClassName.get("java.util", "Iterator");
  private static final ClassName BLOCKING_SERVER_CALL =
      ClassName.get("io.github.sineaggi.grpc.bss.runtime", "BlockingServerCall");
  private static final ClassName EXECUTOR = ClassName.get("java.util.concurrent", "Executor");
  private static final ClassName REJECTED_EXECUTION_EXCEPTION =
      ClassName.get("java.util.concurrent", "RejectedExecutionException");
  private static final ClassName BLOCKING_CALL_DISPATCHER =
      ClassName.get("io.github.sineaggi.grpc.bss.runtime", "BlockingCallDispatcher");
  private static final ClassName NOT_OVERRIDDEN_EXCEPTION =
      ClassName.get("io.github.sineaggi.grpc.bss.runtime", "NotOverriddenException");
  private static final ClassName SERVER_CALLS = ClassName.get("io.grpc.stub", "ServerCalls");
  private static final ClassName BLOCKING_RESPONSE_WRITER =
      ClassName.get("io.github.sineaggi.grpc.bss.runtime", "BlockingResponseWriter");
  private static final ClassName NULL_MARKED =
      ClassName.get("org.jspecify.annotations", "NullMarked");
  private static final ClassName GRPC_GENERATED =
      ClassName.get("io.grpc.stub.annotations", "GrpcGenerated");
  private static final ClassName PROTOBUF_GENERATED =
      ClassName.get("com.google.protobuf", "Generated");

  private final GeneratorOptions options;

  public ServiceCodeGenerator() {
    this(GeneratorOptions.defaults());
  }

  public ServiceCodeGenerator(GeneratorOptions options) {
    this.options = options;
  }

  public List<JavaFile> generate(Descriptors.FileDescriptor file) {
    List<JavaFile> results = new ArrayList<>();
    String javaPackage = JavaNames.javaPackage(file);
    for (Descriptors.ServiceDescriptor service : file.getServices()) {
      results.add(generateService(file, javaPackage, service));
    }
    return results;
  }

  private static String methodDescriptorAccessor(String protoMethodName) {
    return "get" + protoMethodName + "Method";
  }

  /**
   * Appends the standard catch chain (shared by every call shape) to a method builder whose
   * current control flow is the {@code try} block guarding a call into user-overridden code, and
   * closes that {@code try}. Order matters: {@code NotOverriddenException} and {@code
   * CancellationException} and {@code StatusRuntimeException} are all {@link RuntimeException}
   * subtypes, so they must precede the generic {@code RuntimeException} catch-all.
   *
   * <p>{@code InterruptedException} is caught alongside {@code CancellationException} for the
   * same reason: an interrupt is how structured concurrency (and application code generally)
   * cancels a thread, so a user override that blocks directly (e.g. {@code Thread.sleep}) and
   * lets it propagate gets the same {@code Status.CANCELLED} treatment as the cooperative
   * checkpoints in {@code BlockingServerCall}/{@code BlockingResponseWriter}. The dispatcher
   * itself never interrupts: RPC cancellation reaches the body through its grpc {@code Context}.
   *
   * <p>A bare {@code RuntimeException} (or any other unchecked exception with no embedded {@link
   * io.grpc.Status}) maps through {@code Status.fromThrowable(e)}, which falls back to {@code
   * Status.UNKNOWN} with the exception as its cause -- not a hardcoded {@code Status.INTERNAL} --
   * so that a downstream {@code ServerInterceptor} can still remap it to something more specific
   * (this mirrors grpc-kotlin's {@code ServerCalls.serverCallListener} exception handling).
   * {@code StatusException}/{@code StatusRuntimeException} are passed through unchanged via {@code
   * responseObserver.onError(e)} so their original status (and any trailers) survive intact,
   * rather than being reconstructed and losing that information.
   *
   * <p>{@code Error} gets its own catch, last and broader than the {@code RuntimeException}
   * catch-all: report it as {@code Status.UNKNOWN} the same way, but then rethrow it rather than
   * swallowing it. Dispatching onto the executor's thread steps outside
   * grpc-java's own {@code catch (Throwable t)} safety net around invoking a service method (see
   * {@code ServerImpl.JumpToApplicationThreadServerStreamListener.internalClose}), which would
   * otherwise be what turns an escaped {@code Error} into a real status instead of an RPC that
   * just hangs. Rethrowing after reporting mirrors grpc-java's own "close, then rethrow" pattern
   * (see {@code ServerCallImpl.sendMessageInternal}'s {@code catch (Error e)}) so the RPC still
   * resolves for the client without suppressing whatever visibility the JVM's default
   * uncaught-exception handling on the dispatched thread would otherwise have given it.
   */
  private static MethodSpec.Builder addStandardCatchBlocks(
      MethodSpec.Builder builder, ClassName grpcClassName, String protoMethodName) {
    return builder
        .nextControlFlow("catch ($T e)", NOT_OVERRIDDEN_EXCEPTION)
        .addStatement(
            "$T.asyncUnimplementedUnaryCall($T."
                + methodDescriptorAccessor(protoMethodName)
                + "(), responseObserver)",
            SERVER_CALLS,
            grpcClassName)
        .nextControlFlow("catch ($T e)", CANCELLATION_EXCEPTION)
        .addStatement(
            "responseObserver.onError($T.CANCELLED.withCause(e).asRuntimeException())", STATUS)
        .nextControlFlow("catch ($T e)", InterruptedException.class)
        .addStatement("$T.currentThread().interrupt()", Thread.class)
        .addStatement(
            "responseObserver.onError($T.CANCELLED.withCause(e).asRuntimeException())", STATUS)
        .nextControlFlow("catch ($T e)", STATUS_EXCEPTION)
        .addStatement("responseObserver.onError(e)")
        .nextControlFlow("catch ($T e)", STATUS_RUNTIME_EXCEPTION)
        .addStatement("responseObserver.onError(e)")
        .nextControlFlow("catch ($T e)", RuntimeException.class)
        .addStatement("responseObserver.onError($T.fromThrowable(e).asRuntimeException())", STATUS)
        .nextControlFlow("catch ($T e)", Error.class)
        .addStatement("responseObserver.onError($T.fromThrowable(e).asRuntimeException())", STATUS)
        .addStatement("throw e")
        .endControlFlow();
  }

  private JavaFile generateService(
      Descriptors.FileDescriptor file, String javaPackage, Descriptors.ServiceDescriptor service) {
    String serviceName = service.getName();
    ClassName implBaseSuper = JavaNames.serviceImplBaseClassName(file, serviceName);
    ClassName grpcClassName = implBaseSuper.enclosingClassName();

    List<MethodSpec> methods = new ArrayList<>();
    for (Descriptors.MethodDescriptor method : service.getMethods()) {
      String protoMethodName = method.getName();
      String methodJavaName = JavaNames.methodJavaName(protoMethodName);
      ClassName requestType = JavaNames.messageClassName(method.getInputType());
      ClassName responseType = JavaNames.messageClassName(method.getOutputType());
      boolean clientStreaming = method.isClientStreaming();
      boolean serverStreaming = method.isServerStreaming();
      if (clientStreaming && serverStreaming) {
        methods.add(
            bidiOverride(grpcClassName, protoMethodName, methodJavaName, requestType, responseType));
        methods.add(bidiAbstract(methodJavaName, requestType, responseType));
      } else if (clientStreaming) {
        methods.add(
            clientStreamingOverride(
                grpcClassName, protoMethodName, methodJavaName, requestType, responseType));
        methods.add(clientStreamingAbstract(methodJavaName, requestType, responseType));
      } else if (serverStreaming) {
        methods.add(
            serverStreamingOverride(
                grpcClassName, protoMethodName, methodJavaName, requestType, responseType));
        methods.add(serverStreamingAbstract(methodJavaName, requestType, responseType));
        methods.add(serverStreamingWriterAbstract(methodJavaName, requestType, responseType));
      } else {
        methods.add(
            unaryOverride(grpcClassName, protoMethodName, methodJavaName, requestType, responseType));
        methods.add(unaryAbstract(methodJavaName, requestType, responseType));
      }
    }

    // Every call shape dispatches its body onto the injected Executor (see BlockingCallDispatcher),
    // so blocking work never occupies grpc's own call-handling executor.
    TypeSpec.Builder implBaseBuilder =
        TypeSpec.classBuilder(serviceName + "BlockingImplBase")
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.ABSTRACT)
            .superclass(implBaseSuper)
            .addField(
                FieldSpec.builder(
                        BLOCKING_CALL_DISPATCHER, "dispatcher", Modifier.PRIVATE, Modifier.FINAL)
                    .build())
            .addMethod(
                MethodSpec.constructorBuilder()
                    .addModifiers(Modifier.PROTECTED)
                    .addParameter(EXECUTOR, "executor")
                    .addStatement("this.dispatcher = new $T(executor)", BLOCKING_CALL_DISPATCHER)
                    .build());

    implBaseBuilder.addMethods(methods);

    // @NullMarked goes on the top-level class only: its scope covers the nested ImplBase. The
    // "generated" marker goes on both, because the nested ImplBase is its own class file and is
    // where every generated method body lives -- coverage tools such as JaCoCo only consult the
    // annotations of the class they are analyzing, so a marker on the wrapper alone would
    // exclude nothing that matters.
    addGeneratedMarker(implBaseBuilder);
    TypeSpec implBase = implBaseBuilder.build();

    TypeSpec.Builder wrapperBuilder =
        TypeSpec.classBuilder(serviceName + "BlockingGrpc")
            .addModifiers(Modifier.PUBLIC, Modifier.FINAL);
    if (options.nullness() == GeneratorOptions.Nullness.JSPECIFY) {
      wrapperBuilder.addAnnotation(NULL_MARKED);
    }
    addGeneratedMarker(wrapperBuilder);
    TypeSpec wrapper =
        wrapperBuilder
            .addMethod(MethodSpec.constructorBuilder().addModifiers(Modifier.PRIVATE).build())
            .addType(implBase)
            .build();

    return JavaFile.builder(javaPackage, wrapper).build();
  }

  private void addGeneratedMarker(TypeSpec.Builder builder) {
    switch (options.generated()) {
      case GRPC:
        builder.addAnnotation(GRPC_GENERATED);
        break;
      case PROTOBUF:
        builder.addAnnotation(PROTOBUF_GENERATED);
        break;
      case NONE:
        break;
    }
  }

  private MethodSpec unaryOverride(
      ClassName grpcClassName,
      String protoMethodName,
      String name,
      TypeName requestType,
      TypeName responseType) {
    MethodSpec.Builder builder =
        MethodSpec.methodBuilder(name)
            .addAnnotation(Override.class)
            .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
            .addParameter(requestType, "request")
            .addParameter(ParameterizedTypeName.get(STREAM_OBSERVER, responseType), "responseObserver")
            .beginControlFlow("try")
            .beginControlFlow("dispatcher.dispatch(() ->")
            .beginControlFlow("try")
            .addStatement("responseObserver.onNext($N(request))", name)
            .addStatement("responseObserver.onCompleted()");
    addStandardCatchBlocks(builder, grpcClassName, protoMethodName);
    return builder
        .endControlFlow(")")
        .nextControlFlow("catch ($T e)", REJECTED_EXECUTION_EXCEPTION)
        .addStatement("responseObserver.onError($T.UNAVAILABLE.withCause(e).asRuntimeException())", STATUS)
        .endControlFlow()
        .build();
  }

  private MethodSpec unaryAbstract(String name, TypeName requestType, TypeName responseType) {
    return MethodSpec.methodBuilder(name)
        .addModifiers(Modifier.PUBLIC)
        .returns(responseType)
        .addParameter(requestType, "request")
        .addException(STATUS_EXCEPTION)
        .addException(InterruptedException.class)
        .addStatement("throw $T.INSTANCE", NOT_OVERRIDDEN_EXCEPTION)
        .build();
  }

  private MethodSpec serverStreamingOverride(
      ClassName grpcClassName,
      String protoMethodName,
      String name,
      TypeName requestType,
      TypeName responseType) {
    TypeName writerType = ParameterizedTypeName.get(BLOCKING_RESPONSE_WRITER, responseType);
    MethodSpec.Builder builder =
        MethodSpec.methodBuilder(name)
            .addAnnotation(Override.class)
            .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
            .addParameter(requestType, "request")
            .addParameter(ParameterizedTypeName.get(STREAM_OBSERVER, responseType), "responseObserver")
            // BlockingResponseWriter's constructor calls setOnReadyHandler(), which grpc only
            // allows during the initial call to the service method, before it returns -- so it
            // must be built here, before dispatch(), not inside the dispatched lambda.
            .addStatement("$T writer = new $T<>(responseObserver)", writerType, BLOCKING_RESPONSE_WRITER)
            .beginControlFlow("try")
            .beginControlFlow("dispatcher.dispatch(() ->")
            .beginControlFlow("try")
            .addStatement("$N(request, writer)", name)
            .addStatement("responseObserver.onCompleted()");
    addStandardCatchBlocks(builder, grpcClassName, protoMethodName);
    return builder
        .endControlFlow(")")
        .nextControlFlow("catch ($T e)", REJECTED_EXECUTION_EXCEPTION)
        .addStatement("responseObserver.onError($T.UNAVAILABLE.withCause(e).asRuntimeException())", STATUS)
        .endControlFlow()
        .build();
  }

  private MethodSpec serverStreamingAbstract(String name, TypeName requestType, TypeName responseType) {
    return MethodSpec.methodBuilder(name)
        .addModifiers(Modifier.PUBLIC)
        .returns(ParameterizedTypeName.get(ITERATOR, responseType))
        .addParameter(requestType, "request")
        .addException(STATUS_EXCEPTION)
        .addException(InterruptedException.class)
        .addStatement("throw $T.INSTANCE", NOT_OVERRIDDEN_EXCEPTION)
        .build();
  }

  private MethodSpec serverStreamingWriterAbstract(
      String name, TypeName requestType, TypeName responseType) {
    TypeName iteratorOfResponse = ParameterizedTypeName.get(ITERATOR, responseType);
    return MethodSpec.methodBuilder(name)
        .addModifiers(Modifier.PUBLIC)
        .addParameter(requestType, "request")
        .addParameter(ParameterizedTypeName.get(BLOCKING_RESPONSE_WRITER, responseType), "writer")
        .addException(STATUS_EXCEPTION)
        .addException(InterruptedException.class)
        .addStatement("$T it = $N(request)", iteratorOfResponse, name)
        .beginControlFlow("while (it.hasNext())")
        // false means the call was canceled: stop pulling from a possibly expensive iterator.
        .beginControlFlow("if (!writer.write(it.next()))")
        .addStatement("return")
        .endControlFlow()
        .endControlFlow()
        .build();
  }

  private MethodSpec clientStreamingOverride(
      ClassName grpcClassName,
      String protoMethodName,
      String name,
      TypeName requestType,
      TypeName responseType) {
    TypeName callType = ParameterizedTypeName.get(BLOCKING_SERVER_CALL, requestType, responseType);
    MethodSpec.Builder builder =
        MethodSpec.methodBuilder(name)
            .addAnnotation(Override.class)
            .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
            .returns(ParameterizedTypeName.get(STREAM_OBSERVER, requestType))
            .addParameter(ParameterizedTypeName.get(STREAM_OBSERVER, responseType), "responseObserver")
            .addStatement("$T call = new $T<>(responseObserver)", callType, BLOCKING_SERVER_CALL)
            .beginControlFlow("try")
            .beginControlFlow("dispatcher.dispatch(() ->")
            .beginControlFlow("try")
            .addStatement("responseObserver.onNext($N(call))", name)
            .addStatement("responseObserver.onCompleted()");
    addStandardCatchBlocks(builder, grpcClassName, protoMethodName);
    return builder
        .endControlFlow(")")
        .nextControlFlow("catch ($T e)", REJECTED_EXECUTION_EXCEPTION)
        .addStatement("responseObserver.onError($T.UNAVAILABLE.withCause(e).asRuntimeException())", STATUS)
        .endControlFlow()
        .addStatement("return call")
        .build();
  }

  private MethodSpec clientStreamingAbstract(String name, TypeName requestType, TypeName responseType) {
    TypeName callType =
        ParameterizedTypeName.get(
            BLOCKING_SERVER_CALL, requestType, WildcardTypeName.subtypeOf(TypeName.OBJECT));
    return MethodSpec.methodBuilder(name)
        .addModifiers(Modifier.PUBLIC)
        .returns(responseType)
        .addParameter(callType, "call")
        .addException(STATUS_EXCEPTION)
        .addException(InterruptedException.class)
        .addStatement("throw $T.INSTANCE", NOT_OVERRIDDEN_EXCEPTION)
        .build();
  }

  private MethodSpec bidiOverride(
      ClassName grpcClassName,
      String protoMethodName,
      String name,
      TypeName requestType,
      TypeName responseType) {
    TypeName callType = ParameterizedTypeName.get(BLOCKING_SERVER_CALL, requestType, responseType);
    MethodSpec.Builder builder =
        MethodSpec.methodBuilder(name)
            .addAnnotation(Override.class)
            .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
            .returns(ParameterizedTypeName.get(STREAM_OBSERVER, requestType))
            .addParameter(ParameterizedTypeName.get(STREAM_OBSERVER, responseType), "responseObserver")
            .addStatement("$T call = new $T<>(responseObserver)", callType, BLOCKING_SERVER_CALL)
            .beginControlFlow("try")
            .beginControlFlow("dispatcher.dispatch(() ->")
            .beginControlFlow("try")
            .addStatement("$N(call)", name)
            .addStatement("responseObserver.onCompleted()");
    addStandardCatchBlocks(builder, grpcClassName, protoMethodName);
    return builder
        .endControlFlow(")")
        .nextControlFlow("catch ($T e)", REJECTED_EXECUTION_EXCEPTION)
        .addStatement("responseObserver.onError($T.UNAVAILABLE.withCause(e).asRuntimeException())", STATUS)
        .endControlFlow()
        .addStatement("return call")
        .build();
  }

  private MethodSpec bidiAbstract(String name, TypeName requestType, TypeName responseType) {
    TypeName callType = ParameterizedTypeName.get(BLOCKING_SERVER_CALL, requestType, responseType);
    return MethodSpec.methodBuilder(name)
        .addModifiers(Modifier.PUBLIC)
        .addParameter(callType, "call")
        .addException(STATUS_EXCEPTION)
        .addException(InterruptedException.class)
        .addStatement("throw $T.INSTANCE", NOT_OVERRIDDEN_EXCEPTION)
        .build();
  }
}
