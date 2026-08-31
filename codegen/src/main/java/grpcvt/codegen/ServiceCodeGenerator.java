package grpcvt.codegen;

import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.DescriptorProtos.MethodDescriptorProto;
import com.google.protobuf.DescriptorProtos.ServiceDescriptorProto;
import com.squareup.javapoet.ClassName;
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
      if (method.getClientStreaming()) {
        continue;
      }
      String methodJavaName = JavaNames.methodJavaName(method.getName());
      ClassName requestType = JavaNames.messageClassName(file, method.getInputType());
      ClassName responseType = JavaNames.messageClassName(file, method.getOutputType());
      if (method.getServerStreaming()) {
        methods.add(serverStreamingOverride(methodJavaName, requestType, responseType));
        methods.add(serverStreamingAbstract(methodJavaName, requestType, responseType));
      } else {
        methods.add(unaryOverride(methodJavaName, requestType, responseType));
        methods.add(unaryAbstract(methodJavaName, requestType, responseType));
      }
    }

    TypeSpec implBase =
        TypeSpec.classBuilder(serviceName + "BlockingImplBase")
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.ABSTRACT)
            .superclass(implBaseSuper)
            .addMethods(methods)
            .build();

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
}
