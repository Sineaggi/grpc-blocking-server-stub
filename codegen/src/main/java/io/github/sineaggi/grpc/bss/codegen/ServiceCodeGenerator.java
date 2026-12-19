package io.github.sineaggi.grpc.bss.codegen;

import com.google.protobuf.Descriptors;
import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.CodeBlock;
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

/**
 * Emits {@code <Service>BlockingGrpc}: a {@code BlockingService} interface of default methods (the
 * blocking analogue of grpc-java's generated {@code AsyncService}), a thin {@code
 * <Service>BlockingImplBase} that is a {@code BindableService}, and a static {@code bindService}
 * that builds the {@code ServerServiceDefinition} from the runtime's {@code BlockingServerCalls}
 * factories, the way grpc-kotlin's generated {@code bindService} does. All dispatch and exception
 * mapping lives in the runtime; nothing here references the upstream {@code ImplBase} or {@code
 * AsyncService}, only the upstream method and service descriptors.
 */
public final class ServiceCodeGenerator {

  private static final String RUNTIME_PACKAGE = "io.github.sineaggi.grpc.bss.runtime";

  private static final ClassName STATUS_EXCEPTION = ClassName.get("io.grpc", "StatusException");
  private static final ClassName BINDABLE_SERVICE = ClassName.get("io.grpc", "BindableService");
  private static final ClassName SERVER_SERVICE_DEFINITION =
      ClassName.get("io.grpc", "ServerServiceDefinition");
  private static final ClassName ITERATOR = ClassName.get("java.util", "Iterator");
  private static final ClassName THREAD_FACTORY =
      ClassName.get("java.util.concurrent", "ThreadFactory");
  private static final ClassName BLOCKING_SERVER_CALL =
      ClassName.get(RUNTIME_PACKAGE, "BlockingServerCall");
  private static final ClassName BLOCKING_SERVER_CALLS =
      ClassName.get(RUNTIME_PACKAGE, "BlockingServerCalls");
  private static final ClassName BLOCKING_CALL_DISPATCHER =
      ClassName.get(RUNTIME_PACKAGE, "BlockingCallDispatcher");
  private static final ClassName NULL_MARKED =
      ClassName.get("org.jspecify.annotations", "NullMarked");
  private static final ClassName GRPC_GENERATED =
      ClassName.get("io.grpc.stub.annotations", "GrpcGenerated");
  private static final ClassName PROTOBUF_GENERATED =
      ClassName.get("com.google.protobuf", "Generated");
  private static final TypeName WILDCARD = WildcardTypeName.subtypeOf(TypeName.OBJECT);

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

  private JavaFile generateService(
      Descriptors.FileDescriptor file, String javaPackage, Descriptors.ServiceDescriptor service) {
    String serviceName = service.getName();
    ClassName grpcClassName = JavaNames.serviceGrpcClassName(file, serviceName);
    ClassName blockingGrpcClassName = JavaNames.blockingGrpcClassName(file, serviceName);
    ClassName blockingServiceName = blockingGrpcClassName.nestedClass("BlockingService");

    TypeSpec.Builder serviceInterface =
        TypeSpec.interfaceBuilder("BlockingService").addModifiers(Modifier.PUBLIC);
    CodeBlock.Builder bindBody =
        CodeBlock.builder()
            .add(
                "return $T.builder($T.getServiceDescriptor())$>$>",
                SERVER_SERVICE_DEFINITION,
                grpcClassName);

    for (Descriptors.MethodDescriptor method : service.getMethods()) {
      String accessor = "get" + method.getName() + "Method";
      String name = JavaNames.methodJavaName(method.getName());
      ClassName requestType = JavaNames.messageClassName(method.getInputType());
      ClassName responseType = JavaNames.messageClassName(method.getOutputType());
      boolean clientStreaming = method.isClientStreaming();
      boolean serverStreaming = method.isServerStreaming();
      String factory;
      if (clientStreaming && serverStreaming) {
        serviceInterface.addMethod(
            bidiDefault(grpcClassName, accessor, name, requestType, responseType));
        factory = "bidiStreamingServerMethodDefinition";
      } else if (clientStreaming) {
        serviceInterface.addMethod(
            clientStreamingDefault(grpcClassName, accessor, name, requestType, responseType));
        factory = "clientStreamingServerMethodDefinition";
      } else if (serverStreaming) {
        serviceInterface.addMethod(
            serverStreamingIteratorDefault(
                grpcClassName, accessor, name, requestType, responseType));
        serviceInterface.addMethod(serverStreamingCallDefault(name, requestType, responseType));
        factory = "serverStreamingServerMethodDefinition";
      } else {
        serviceInterface.addMethod(
            unaryDefault(grpcClassName, accessor, name, requestType, responseType));
        factory = "unaryServerMethodDefinition";
      }
      // The method reference resolves against the functional interface's arity and parameter
      // types; for server streaming that selects the two-argument handle overload.
      bindBody.add(
          "\n.addMethod($T.$L(dispatcher, $T.$L(), service::$N))",
          BLOCKING_SERVER_CALLS,
          factory,
          grpcClassName,
          accessor,
          name);
    }
    bindBody.add("\n.build();\n$<$<");

    // Mirrors upstream's static bindService(AsyncService) arity: the base class already has a
    // no-arg constructor, so the static bind should not be the one place a ThreadFactory is
    // mandatory.
    MethodSpec defaultBind =
        MethodSpec.methodBuilder("bindService")
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
            .returns(SERVER_SERVICE_DEFINITION)
            .addParameter(blockingServiceName, "service")
            .addStatement("return bindService(service, new $T())", BLOCKING_CALL_DISPATCHER)
            .build();
    MethodSpec publicBind =
        MethodSpec.methodBuilder("bindService")
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
            .returns(SERVER_SERVICE_DEFINITION)
            .addParameter(blockingServiceName, "service")
            .addParameter(THREAD_FACTORY, "threadFactory")
            .addStatement(
                "return bindService(service, new $T(threadFactory))", BLOCKING_CALL_DISPATCHER)
            .build();
    MethodSpec privateBind =
        MethodSpec.methodBuilder("bindService")
            .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
            .returns(SERVER_SERVICE_DEFINITION)
            .addParameter(blockingServiceName, "service")
            .addParameter(BLOCKING_CALL_DISPATCHER, "dispatcher")
            .addCode(bindBody.build())
            .build();

    TypeSpec.Builder implBaseBuilder =
        TypeSpec.classBuilder(serviceName + "BlockingImplBase")
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.ABSTRACT)
            .addSuperinterface(BINDABLE_SERVICE)
            .addSuperinterface(blockingServiceName)
            .addField(
                FieldSpec.builder(
                        BLOCKING_CALL_DISPATCHER, "dispatcher", Modifier.PRIVATE, Modifier.FINAL)
                    .build())
            .addMethod(
                MethodSpec.constructorBuilder()
                    .addModifiers(Modifier.PROTECTED)
                    .addStatement("this.dispatcher = new $T()", BLOCKING_CALL_DISPATCHER)
                    .build())
            .addMethod(
                MethodSpec.constructorBuilder()
                    .addModifiers(Modifier.PROTECTED)
                    .addParameter(THREAD_FACTORY, "threadFactory")
                    .addStatement(
                        "this.dispatcher = new $T(threadFactory)", BLOCKING_CALL_DISPATCHER)
                    .build())
            .addMethod(
                MethodSpec.methodBuilder("bindService")
                    .addAnnotation(Override.class)
                    .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                    .returns(SERVER_SERVICE_DEFINITION)
                    .addStatement("return $T.bindService(this, dispatcher)", blockingGrpcClassName)
                    .build());
    // The "generated" marker goes on every nested type as well as the wrapper: the interface and
    // the base class are their own class files, and the interface's default methods are generated
    // bodies too. Coverage tools such as JaCoCo only consult the annotations of the class they are
    // analysing, so a marker on the wrapper alone would exclude nothing that matters. (Upstream's
    // AsyncService carries no marker; its defaults are one line each, ours are what a consumer
    // would otherwise see as uncovered generated code.)
    addGeneratedMarker(serviceInterface);
    addGeneratedMarker(implBaseBuilder);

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
            .addMethod(defaultBind)
            .addMethod(publicBind)
            .addMethod(privateBind)
            .addType(serviceInterface.build())
            .addType(implBaseBuilder.build())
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

  /**
   * An interface default with the shared throws clause; JavaPoet prints PUBLIC+DEFAULT as {@code
   * default}.
   */
  private static MethodSpec.Builder defaultMethod(String name) {
    return MethodSpec.methodBuilder(name)
        .addModifiers(Modifier.PUBLIC, Modifier.DEFAULT)
        .addException(STATUS_EXCEPTION)
        .addException(InterruptedException.class);
  }

  private static MethodSpec unimplemented(
      MethodSpec.Builder builder, ClassName grpcClassName, String accessor) {
    return builder
        .addStatement(
            "throw $T.unimplementedCall($T.$L())", BLOCKING_SERVER_CALLS, grpcClassName, accessor)
        .build();
  }

  private static MethodSpec unaryDefault(
      ClassName grpcClassName,
      String accessor,
      String name,
      TypeName requestType,
      TypeName responseType) {
    return unimplemented(
        defaultMethod(name).returns(responseType).addParameter(requestType, "request"),
        grpcClassName,
        accessor);
  }

  private static MethodSpec serverStreamingIteratorDefault(
      ClassName grpcClassName,
      String accessor,
      String name,
      TypeName requestType,
      TypeName responseType) {
    return unimplemented(
        defaultMethod(name)
            .returns(ParameterizedTypeName.get(ITERATOR, responseType))
            .addParameter(requestType, "request"),
        grpcClassName,
        accessor);
  }

  /** The overload the bridge invokes; its default drains the iterator overload. */
  private static MethodSpec serverStreamingCallDefault(
      String name, TypeName requestType, TypeName responseType) {
    TypeName iteratorOfResponse = ParameterizedTypeName.get(ITERATOR, responseType);
    return defaultMethod(name)
        .addParameter(requestType, "request")
        .addParameter(
            ParameterizedTypeName.get(BLOCKING_SERVER_CALL, WILDCARD, responseType), "call")
        .addStatement("$T it = $N(request)", iteratorOfResponse, name)
        .beginControlFlow("while (it.hasNext())")
        // false means the call was canceled: stop pulling from a possibly expensive iterator.
        .beginControlFlow("if (!call.write(it.next()))")
        .addStatement("return")
        .endControlFlow()
        .endControlFlow()
        .build();
  }

  private static MethodSpec clientStreamingDefault(
      ClassName grpcClassName,
      String accessor,
      String name,
      TypeName requestType,
      TypeName responseType) {
    return unimplemented(
        defaultMethod(name)
            .returns(responseType)
            .addParameter(
                ParameterizedTypeName.get(BLOCKING_SERVER_CALL, requestType, WILDCARD), "call"),
        grpcClassName,
        accessor);
  }

  private static MethodSpec bidiDefault(
      ClassName grpcClassName,
      String accessor,
      String name,
      TypeName requestType,
      TypeName responseType) {
    return unimplemented(
        defaultMethod(name)
            .addParameter(
                ParameterizedTypeName.get(BLOCKING_SERVER_CALL, requestType, responseType), "call"),
        grpcClassName,
        accessor);
  }
}
