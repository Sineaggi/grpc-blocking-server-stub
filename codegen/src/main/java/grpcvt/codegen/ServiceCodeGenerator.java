package grpcvt.codegen;

import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.DescriptorProtos.MethodDescriptorProto;
import com.google.protobuf.DescriptorProtos.ServiceDescriptorProto;
import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.FieldSpec;
import com.squareup.javapoet.JavaFile;
import com.squareup.javapoet.MethodSpec;
import com.squareup.javapoet.ParameterizedTypeName;
import com.squareup.javapoet.TypeName;
import com.squareup.javapoet.TypeSpec;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.Modifier;

public final class ServiceCodeGenerator {

  private static final ClassName STATUS = ClassName.get("io.grpc", "Status");
  private static final ClassName STATUS_EXCEPTION = ClassName.get("io.grpc", "StatusException");
  private static final ClassName STREAM_OBSERVER = ClassName.get("io.grpc.stub", "StreamObserver");
  private static final ClassName ITERATOR = ClassName.get("java.util", "Iterator");
  private static final ClassName BLOCKING_SERVER_CALL = ClassName.get("grpcvt.runtime", "BlockingServerCall");
  private static final ClassName THREAD = ClassName.get(Thread.class);
  private static final ClassName THREAD_FACTORY = ClassName.get("java.util.concurrent", "ThreadFactory");
  private static final ClassName REJECTED_EXECUTION_EXCEPTION =
      ClassName.get("java.util.concurrent", "RejectedExecutionException");
  private static final ClassName BLOCKING_CALL_DISPATCHER =
      ClassName.get("grpcvt.runtime", "BlockingCallDispatcher");

  public List<JavaFile> generate(FileDescriptorProto file) {
    List<JavaFile> results = new ArrayList<>();
    String javaPackage = JavaNames.javaPackage(file);
    for (ServiceDescriptorProto service : file.getServiceList()) {
      results.add(generateService(file, javaPackage, service));
    }
    return results;
  }

  private JavaFile generateService(
      FileDescriptorProto file, String javaPackage, ServiceDescriptorProto service) {
    String serviceName = service.getName();
    ClassName implBaseSuper = JavaNames.serviceImplBaseClassName(file, serviceName);

    List<MethodSpec> methods = new ArrayList<>();
    for (MethodDescriptorProto method : service.getMethodList()) {
      String methodJavaName = JavaNames.methodJavaName(method.getName());
      ClassName requestType = JavaNames.messageClassName(file, method.getInputType());
      ClassName responseType = JavaNames.messageClassName(file, method.getOutputType());
      boolean clientStreaming = method.getClientStreaming();
      boolean serverStreaming = method.getServerStreaming();
      if (clientStreaming && serverStreaming) {
        methods.add(bidiOverride(methodJavaName, requestType, responseType));
        methods.add(bidiAbstract(methodJavaName, requestType, responseType));
      } else if (clientStreaming) {
        methods.add(clientStreamingOverride(methodJavaName, requestType, responseType));
        methods.add(clientStreamingAbstract(methodJavaName, requestType, responseType));
      } else if (serverStreaming) {
        methods.add(serverStreamingOverride(methodJavaName, requestType, responseType));
        methods.add(serverStreamingAbstract(methodJavaName, requestType, responseType));
      } else {
        methods.add(unaryOverride(methodJavaName, requestType, responseType));
        methods.add(unaryAbstract(methodJavaName, requestType, responseType));
      }
    }

    boolean needsDispatcher =
        service.getMethodList().stream().anyMatch(MethodDescriptorProto::getClientStreaming);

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

  private MethodSpec unaryOverride(String name, TypeName requestType, TypeName responseType) {
    return MethodSpec.methodBuilder(name)
        .addAnnotation(Override.class)
        .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
        .addParameter(requestType, "request")
        .addParameter(ParameterizedTypeName.get(STREAM_OBSERVER, responseType), "responseObserver")
        .beginControlFlow("try")
        .addStatement("responseObserver.onNext($N(request))", name)
        .addStatement("responseObserver.onCompleted()")
        .nextControlFlow("catch ($T e)", STATUS_EXCEPTION)
        .addStatement("responseObserver.onError(e)")
        .nextControlFlow("catch ($T e)", RuntimeException.class)
        .addStatement("responseObserver.onError($T.INTERNAL.withCause(e).asRuntimeException())", STATUS)
        .endControlFlow()
        .build();
  }

  private MethodSpec unaryAbstract(String name, TypeName requestType, TypeName responseType) {
    return MethodSpec.methodBuilder(name)
        .addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT)
        .returns(responseType)
        .addParameter(requestType, "request")
        .addException(STATUS_EXCEPTION)
        .build();
  }

  private MethodSpec serverStreamingOverride(String name, TypeName requestType, TypeName responseType) {
    TypeName iteratorOfResponse = ParameterizedTypeName.get(ITERATOR, responseType);
    return MethodSpec.methodBuilder(name)
        .addAnnotation(Override.class)
        .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
        .addParameter(requestType, "request")
        .addParameter(ParameterizedTypeName.get(STREAM_OBSERVER, responseType), "responseObserver")
        .beginControlFlow("try")
        .addStatement("$T it = $N(request)", iteratorOfResponse, name)
        .beginControlFlow("while (it.hasNext())")
        .addStatement("responseObserver.onNext(it.next())")
        .endControlFlow()
        .addStatement("responseObserver.onCompleted()")
        .nextControlFlow("catch ($T e)", STATUS_EXCEPTION)
        .addStatement("responseObserver.onError(e)")
        .nextControlFlow("catch ($T e)", RuntimeException.class)
        .addStatement("responseObserver.onError($T.INTERNAL.withCause(e).asRuntimeException())", STATUS)
        .endControlFlow()
        .build();
  }

  private MethodSpec serverStreamingAbstract(String name, TypeName requestType, TypeName responseType) {
    return MethodSpec.methodBuilder(name)
        .addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT)
        .returns(ParameterizedTypeName.get(ITERATOR, responseType))
        .addParameter(requestType, "request")
        .addException(STATUS_EXCEPTION)
        .build();
  }

  private MethodSpec clientStreamingOverride(String name, TypeName requestType, TypeName responseType) {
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
    TypeName callType = ParameterizedTypeName.get(BLOCKING_SERVER_CALL, requestType, responseType);
    return MethodSpec.methodBuilder(name)
        .addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT)
        .returns(responseType)
        .addParameter(callType, "call")
        .addException(STATUS_EXCEPTION)
        .build();
  }

  private MethodSpec bidiOverride(String name, TypeName requestType, TypeName responseType) {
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
        .addModifiers(Modifier.PUBLIC, Modifier.ABSTRACT)
        .addParameter(callType, "call")
        .addException(STATUS_EXCEPTION)
        .build();
  }
}
