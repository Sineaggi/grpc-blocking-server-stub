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
  private static final ClassName STREAM_OBSERVER = ClassName.get("io.grpc.stub", "StreamObserver");
  private static final ClassName ITERATOR = ClassName.get("java.util", "Iterator");
  private static final ClassName BLOCKING_SERVER_CALL =
      ClassName.get("io.github.sineaggi.grpc.bss.runtime", "BlockingServerCall");
  private static final ClassName THREAD = ClassName.get(Thread.class);
  private static final ClassName THREAD_FACTORY = ClassName.get("java.util.concurrent", "ThreadFactory");
  private static final ClassName REJECTED_EXECUTION_EXCEPTION =
      ClassName.get("java.util.concurrent", "RejectedExecutionException");
  private static final ClassName BLOCKING_CALL_DISPATCHER =
      ClassName.get("io.github.sineaggi.grpc.bss.runtime", "BlockingCallDispatcher");
  private static final ClassName NOT_OVERRIDDEN_EXCEPTION =
      ClassName.get("io.github.sineaggi.grpc.bss.runtime", "NotOverriddenException");
  private static final ClassName SERVER_CALLS = ClassName.get("io.grpc.stub", "ServerCalls");
  private static final ClassName BLOCKING_RESPONSE_WRITER =
      ClassName.get("io.github.sineaggi.grpc.bss.runtime", "BlockingResponseWriter");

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

    boolean needsDispatcher =
        service.getMethods().stream().anyMatch(Descriptors.MethodDescriptor::isClientStreaming);

    TypeSpec.Builder implBaseBuilder =
        TypeSpec.classBuilder(serviceName + "BlockingImplBase")
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.ABSTRACT)
            .superclass(implBaseSuper);

    if (needsDispatcher) {
      implBaseBuilder
          .addField(
              FieldSpec.builder(
                      BLOCKING_CALL_DISPATCHER, "dispatcher", Modifier.PRIVATE, Modifier.FINAL)
                  .build())
          .addMethod(
              MethodSpec.constructorBuilder()
                  .addModifiers(Modifier.PROTECTED)
                  .addStatement("this($T.ofVirtual().factory())", THREAD)
                  .build())
          .addMethod(
              MethodSpec.constructorBuilder()
                  .addModifiers(Modifier.PROTECTED)
                  .addParameter(THREAD_FACTORY, "threadFactory")
                  .addStatement("this.dispatcher = new $T(threadFactory)", BLOCKING_CALL_DISPATCHER)
                  .build());
    }

    implBaseBuilder.addMethods(methods);
    TypeSpec implBase = implBaseBuilder.build();

    TypeSpec wrapper =
        TypeSpec.classBuilder(serviceName + "BlockingGrpc")
            .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
            .addMethod(MethodSpec.constructorBuilder().addModifiers(Modifier.PRIVATE).build())
            .addType(implBase)
            .build();

    return JavaFile.builder(javaPackage, wrapper).build();
  }

  private MethodSpec unaryOverride(
      ClassName grpcClassName,
      String protoMethodName,
      String name,
      TypeName requestType,
      TypeName responseType) {
    return MethodSpec.methodBuilder(name)
        .addAnnotation(Override.class)
        .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
        .addParameter(requestType, "request")
        .addParameter(ParameterizedTypeName.get(STREAM_OBSERVER, responseType), "responseObserver")
        .beginControlFlow("try")
        .addStatement("responseObserver.onNext($N(request))", name)
        .addStatement("responseObserver.onCompleted()")
        .nextControlFlow("catch ($T e)", NOT_OVERRIDDEN_EXCEPTION)
        .addStatement(
            "$T.asyncUnimplementedUnaryCall($T."
                + methodDescriptorAccessor(protoMethodName)
                + "(), responseObserver)",
            SERVER_CALLS,
            grpcClassName)
        .nextControlFlow("catch ($T e)", STATUS_EXCEPTION)
        .addStatement("responseObserver.onError(e)")
        .nextControlFlow("catch ($T e)", RuntimeException.class)
        .addStatement("responseObserver.onError($T.INTERNAL.withCause(e).asRuntimeException())", STATUS)
        .endControlFlow()
        .build();
  }

  private MethodSpec unaryAbstract(String name, TypeName requestType, TypeName responseType) {
    return MethodSpec.methodBuilder(name)
        .addModifiers(Modifier.PUBLIC)
        .returns(responseType)
        .addParameter(requestType, "request")
        .addException(STATUS_EXCEPTION)
        .addStatement("throw $T.INSTANCE", NOT_OVERRIDDEN_EXCEPTION)
        .build();
  }

  private MethodSpec serverStreamingOverride(
      ClassName grpcClassName,
      String protoMethodName,
      String name,
      TypeName requestType,
      TypeName responseType) {
    return MethodSpec.methodBuilder(name)
        .addAnnotation(Override.class)
        .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
        .addParameter(requestType, "request")
        .addParameter(ParameterizedTypeName.get(STREAM_OBSERVER, responseType), "responseObserver")
        .beginControlFlow("try")
        .addStatement(
            "$N(request, new $T<>(responseObserver))", name, BLOCKING_RESPONSE_WRITER)
        .addStatement("responseObserver.onCompleted()")
        .nextControlFlow("catch ($T e)", NOT_OVERRIDDEN_EXCEPTION)
        .addStatement(
            "$T.asyncUnimplementedUnaryCall($T."
                + methodDescriptorAccessor(protoMethodName)
                + "(), responseObserver)",
            SERVER_CALLS,
            grpcClassName)
        .nextControlFlow("catch ($T e)", STATUS_EXCEPTION)
        .addStatement("responseObserver.onError(e)")
        .nextControlFlow("catch ($T e)", RuntimeException.class)
        .addStatement("responseObserver.onError($T.INTERNAL.withCause(e).asRuntimeException())", STATUS)
        .endControlFlow()
        .build();
  }

  private MethodSpec serverStreamingAbstract(String name, TypeName requestType, TypeName responseType) {
    return MethodSpec.methodBuilder(name)
        .addModifiers(Modifier.PUBLIC)
        .returns(ParameterizedTypeName.get(ITERATOR, responseType))
        .addParameter(requestType, "request")
        .addException(STATUS_EXCEPTION)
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
        .addStatement("$T it = $N(request)", iteratorOfResponse, name)
        .beginControlFlow("while (it.hasNext())")
        .addStatement("writer.write(it.next())")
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
    return MethodSpec.methodBuilder(name)
        .addAnnotation(Override.class)
        .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
        .returns(ParameterizedTypeName.get(STREAM_OBSERVER, requestType))
        .addParameter(ParameterizedTypeName.get(STREAM_OBSERVER, responseType), "responseObserver")
        .addStatement("$T call = new $T<>(responseObserver)", callType, BLOCKING_SERVER_CALL)
        .beginControlFlow("try")
        .beginControlFlow("dispatcher.dispatch(() ->")
        .beginControlFlow("try")
        .addStatement("responseObserver.onNext($N(call))", name)
        .addStatement("responseObserver.onCompleted()")
        .nextControlFlow("catch ($T e)", NOT_OVERRIDDEN_EXCEPTION)
        .addStatement(
            "$T.asyncUnimplementedUnaryCall($T."
                + methodDescriptorAccessor(protoMethodName)
                + "(), responseObserver)",
            SERVER_CALLS,
            grpcClassName)
        .nextControlFlow("catch ($T e)", STATUS_EXCEPTION)
        .addStatement("responseObserver.onError(e)")
        .nextControlFlow("catch ($T e)", RuntimeException.class)
        .addStatement("responseObserver.onError($T.INTERNAL.withCause(e).asRuntimeException())", STATUS)
        .endControlFlow()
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
    return MethodSpec.methodBuilder(name)
        .addAnnotation(Override.class)
        .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
        .returns(ParameterizedTypeName.get(STREAM_OBSERVER, requestType))
        .addParameter(ParameterizedTypeName.get(STREAM_OBSERVER, responseType), "responseObserver")
        .addStatement("$T call = new $T<>(responseObserver)", callType, BLOCKING_SERVER_CALL)
        .beginControlFlow("try")
        .beginControlFlow("dispatcher.dispatch(() ->")
        .beginControlFlow("try")
        .addStatement("$N(call)", name)
        .addStatement("responseObserver.onCompleted()")
        .nextControlFlow("catch ($T e)", NOT_OVERRIDDEN_EXCEPTION)
        .addStatement(
            "$T.asyncUnimplementedUnaryCall($T."
                + methodDescriptorAccessor(protoMethodName)
                + "(), responseObserver)",
            SERVER_CALLS,
            grpcClassName)
        .nextControlFlow("catch ($T e)", STATUS_EXCEPTION)
        .addStatement("responseObserver.onError(e)")
        .nextControlFlow("catch ($T e)", RuntimeException.class)
        .addStatement("responseObserver.onError($T.INTERNAL.withCause(e).asRuntimeException())", STATUS)
        .endControlFlow()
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
        .addStatement("throw $T.INSTANCE", NOT_OVERRIDDEN_EXCEPTION)
        .build();
  }
}
