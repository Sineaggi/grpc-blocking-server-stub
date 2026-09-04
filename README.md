# grpc-blocking-server-stub

**Blocking server stubs for [gRPC Java](https://github.com/grpc/grpc-java), generated for
[virtual threads](https://openjdk.org/jeps/444).**

gRPC's generated Java server code comes in two flavors: an `ImplBase` you override with async,
`StreamObserver`-callback methods, or (as of grpc-java's newer "stub v2" work) a blocking style for
*clients*. There's no equivalent blocking style for the **server** side. grpc-bss fills that gap: a
`protoc` plugin that generates a second `*BlockingImplBase` per service, where every RPC — unary,
server-streaming, client-streaming, and bidi — is a plain, synchronous, exception-throwing Java method
that reads and returns values directly, with no `StreamObserver` in sight. Each blocking method body
runs on its own thread, created by a `ThreadFactory` you supply to the base class's constructor —
pass `Thread.ofVirtual().factory()` and writing straightforward, sequential server code no longer
costs you a platform thread per in-flight call.

## Why

Async `StreamObserver`-based service code is hard to write correctly by hand — it's easy to violate
gRPC's threading and flow-control contracts. The traditional fix, `grpc-java`'s `ExecutorService`-backed
blocking wrapper pattern, works but costs one platform thread per concurrent RPC. Virtual threads
remove that cost: parking a virtual thread inside a blocking `read()`/`write()` call is cheap, so a
straight-line, blocking implementation is both simpler to write and just as scalable as the async one.

## What gets generated

Given a service in a `.proto` file, grpc-bss's plugin emits a `<Service>BlockingGrpc` class alongside
grpc-java's own generated code, containing a `<Service>BlockingImplBase` you extend. Every RPC shape
gets a synchronous method to override:

```protobuf
service RouteGuide {
  rpc GetFeature(Point) returns (Feature) {}
  rpc ListFeatures(Rectangle) returns (stream Feature) {}
  rpc RecordRoute(stream Point) returns (RouteSummary) {}
  rpc RouteChat(stream RouteNote) returns (stream RouteNote) {}
}
```

```java
public final class RouteGuideServer extends RouteGuideBlockingGrpc.RouteGuideBlockingImplBase {

  public RouteGuideServer() {
    super(Thread.ofVirtual().factory()); // every *BlockingImplBase requires an explicit ThreadFactory
  }

  // Unary: take the request, return the response.
  @Override
  public Feature getFeature(Point request) throws StatusException { ... }

  // Server-streaming: two ways to implement the same RPC, pick whichever reads better.
  // (1) return an Iterator, or (2) write directly to a BlockingResponseWriter.
  @Override
  public Iterator<Feature> listFeatures(Rectangle request) throws StatusException { ... }
  // public void listFeatures(Rectangle request, BlockingResponseWriter<Feature> writer) { ... }

  // Client-streaming: pull inbound messages with read(), which returns null once the client has
  // half-closed, then return the single response.
  @Override
  public RouteSummary recordRoute(BlockingServerCall<Point, ?> call) throws StatusException {
    Point point;
    while ((point = call.read()) != null) {
      ...
    }
    return RouteSummary.newBuilder()...build();
  }

  // Bidi: read and write on the same call, in whatever order the RPC needs.
  @Override
  public void routeChat(BlockingServerCall<RouteNote, RouteNote> call) throws StatusException {
    RouteNote note;
    while ((note = call.read()) != null) {
      ...
      call.write(note);
    }
  }
}
```

No RPC method is required to be overridden — leaving one alone doesn't break compilation. It falls back
to a runtime `UNIMPLEMENTED` status at call time, delegating to grpc-java's own
`ServerCalls.asyncUnimplementedUnaryCall`, so the message text matches what upstream grpc-java produces
for an unimplemented method. Every RPC shape maps exceptions from the override the same way:
`StatusException`/`StatusRuntimeException` pass through unchanged, so their original status (and any
trailers) survive intact; a `CancellationException` (e.g. from a cancelled `StructuredTaskScope`) maps
to `Status.CANCELLED`; and any other unchecked exception maps through `Status.fromThrowable(e)` — which
falls back to `Status.UNKNOWN` with the exception as its cause, not a hardcoded `Status.INTERNAL` — so a
downstream `ServerInterceptor` can still remap it to something more specific. An `Error` gets the same
`Status.UNKNOWN` treatment, then is rethrown rather than swallowed — dispatching onto its own thread steps
outside grpc-java's own safety net around invoking a service method (which is what normally turns an
escaped `Error` into a real status instead of a hung RPC), so this restores that guarantee at the
dispatch boundary instead, the same "report, then rethrow" pattern grpc-java's own internals use.

Every override method's `throws` clause also permits `InterruptedException`, for the same reason as
`CancellationException`: it's caught and mapped to `Status.CANCELLED` too. This means you don't have to
hand-roll a `catch (InterruptedException e)` in every method that makes an interruptible blocking call of
its own (`Thread.sleep`, `BlockingQueue.take()`, etc.) just to convert it into a proper cancelled status
— you can let it propagate, and `BlockingCallDispatcher`'s cancellation-to-interrupt bridge (see below)
will already be the one delivering it when the RPC is actually cancelled.

For the client-streaming case, `BlockingServerCall<Point, ?>`'s response-type generic is deliberately
erased to `?` (the same convention grpc-java's own blocking client stubs use for the unused half of a
call) — the response goes back via the method's return value, so the parameter type makes `write()`
uncallable with a real argument. Bidi keeps both generics live since it genuinely needs to read and
write on the same call.

## Modules

- **`codegen`** — the `protoc-gen-grpc-bss` plugin (`io.github.sineaggi.grpc.bss.codegen.Main`). Reads a
  `CodeGeneratorRequest` from stdin, builds each service's `*BlockingImplBase` with
  [JavaPoet](https://github.com/square/javapoet), and writes the `CodeGeneratorResponse`. Has no
  compile-time dependency on `runtime` — every runtime type it references is a fully-qualified name.
- **`runtime`** — the small library the generated code depends on at runtime:
  - `BlockingServerCall<ReqT, RespT>` — the `read()`/`hasNext()`/`write()` handle passed to
    client-streaming and bidi overrides. Deliberately the same shape and contract as grpc-java's
    v2 blocking client handle, `io.grpc.stub.BlockingClientCall`: `read()` returns `null` once
    the stream has closed, `hasNext()` peeks without consuming, `write()` reports whether the
    client is still listening.
  - `BlockingResponseWriter<RespT>` — the write-only handle passed to the server-streaming writer
    overload.
  - `BlockingCallDispatcher` — runs every RPC's blocking method body on a thread from the
    `ThreadFactory` passed to the generated base class's constructor (typically a
    virtual-thread-per-call factory), keeping the request-handling thread free while the blocking
    implementation runs. It propagates the calling thread's grpc `Context` onto that thread, and
    bridges the RPC's cancellation to a real `Thread.interrupt()` on it — so a handler blocked in an
    interruptible call (I/O, `Thread.sleep`, etc.) is actually pre-empted when the client cancels,
    not just left to run to completion.

    Only grpc `Context` crosses this boundary. Virtual threads don't support
    `InheritableThreadLocal` (a deliberate JDK design choice), so anything your app keeps in a plain
    `ThreadLocal`/`InheritableThreadLocal` — MDC, `SecurityContextHolder` in thread-local mode, a
    tracer not wired through grpc `Context`, etc. — will not be visible inside a dispatched handler
    unless you propagate it yourself.
  - `NotOverriddenException` — a stack-trace-free singleton sentinel used internally to detect an
    unoverridden method and fall back to `UNIMPLEMENTED`.
- **`example`** — the classic gRPC `route_guide` service implemented against the generated blocking
  stub (`RouteGuideServer`), plus real in-process end-to-end tests covering all four RPC shapes, the
  server-streaming writer overload, and unimplemented-method behavior.

## Using it

Both modules are on Maven Central under the `io.github.sineaggi.grpc.bss` group:

- `grpc-bss-runtime` — the runtime library generated code depends on.
- `grpc-bss-codegen` — the `protoc-gen-grpc-bss` plugin. The classifier-less jar is a regular library
  with its dependencies (protobuf-java, JavaPoet) declared in the POM; the `all` classifier is a
  self-contained fat jar runnable via `java -jar`.

Wire the plugin into a module's Gradle build alongside the standard `protoc-gen-grpc-java` plugin:

```kotlin
dependencies {
  implementation("io.github.sineaggi.grpc.bss:grpc-bss-runtime:0.2.0")
}

protobuf {
  protoc { artifact = "com.google.protobuf:protoc:<version>" }
  plugins {
    register("grpc") { artifact = "io.grpc:protoc-gen-grpc-java:<version>" }
    register("grpcbss") { artifact = "io.github.sineaggi.grpc.bss:grpc-bss-codegen:0.2.0:all@jar" }
  }
  generateProtoTasks {
    all().configureEach { plugins { register("grpc"); register("grpcbss") } }
  }
}
```

The `:all@jar` suffix is required: protobuf-gradle-plugin always fills in a classifier (defaulting to
the current OS/arch, e.g. `osx-aarch_64`) and an extension (defaulting to `exe`) when resolving a
plugin artifact, so the classifier-less jar cannot be referenced this way. Given a `.jar` it
generates a small `java -jar` launcher script for protoc automatically.

Then extend the generated `<Service>BlockingGrpc.<Service>BlockingImplBase`. See
[`example/build.gradle.kts`](example/build.gradle.kts) for an in-repo setup that feeds the same fat
jar to the plugin via `path` instead of a published coordinate.

### Plugin options

Options are passed the same way as to any protoc plugin: `--grpcbss_opt=key=value` on the protoc
command line, or `option("key=value")` on the plugin registration inside `generateProtoTasks`:

```kotlin
generateProtoTasks {
  all().configureEach {
    plugins {
      register("grpc")
      register("grpcbss") { option("nullness=none"); option("generated=protobuf") }
    }
  }
}
```

| Option      | Values                      | Default    | Effect                                                                                                   |
|-------------|-----------------------------|------------|----------------------------------------------------------------------------------------------------------|
| `nullness`  | `jspecify`, `none`          | `jspecify` | `@org.jspecify.annotations.NullMarked` on each generated class, so Kotlin and Java nullness checkers see real non-null types instead of platform types. |
| `generated` | `grpc`, `protobuf`, `none`  | `grpc`     | Which "generated code" marker to emit on the generated classes (both the outer `<Service>BlockingGrpc` and the nested `BlockingImplBase`, where the method bodies live). `grpc` is `@io.grpc.stub.annotations.GrpcGenerated`, from grpc-stub (already on your classpath), with class-file retention -- so coverage tools such as JaCoCo, which skip classes carrying an annotation named `*Generated`, exclude the generated code. `protobuf` is `@com.google.protobuf.Generated`, which has *source* retention: it never reaches a class file, so it only helps source-level tooling. |

Unknown options or values fail the build with a message listing what is accepted.

The `runtime` module is `@NullMarked` itself and exposes `org.jspecify:jspecify` as an `api`
dependency, so the default `nullness=jspecify` needs no extra setup: the annotation classes reach
your compile classpath through `grpc-bss-runtime`. `BlockingServerCall.read()` is the one
`@Nullable` in the API -- it returns `null` at end of stream, which is why the loops above use it
as their condition: `while ((msg = call.read()) != null)`. Guarding with `hasNext()` instead also
works within one thread, but a nullness checker can't see that coupling, so the sentinel form is
the one that stays warning-free.

In Kotlin, where `read()` is `ReqT?` under strict JSpecify, the same two shapes are:

```kotlin
while (true) {
  val point = call.read() ?: break   // smart-cast to Point from here on
  ...
}

generateSequence { call.read() }     // Sequence<Point>: stops at the first null, pulls lazily
  .forEach { point -> ... }
```

The `hasNext()`-guarded loop compiles in Kotlin only with `call.read()!!`, for the same reason.

## Building

```
./gradlew test
```

Requires JDK 21+. This runs the full suite across all three modules, including `example`'s real
in-process server/client end-to-end tests.

## License

Apache License 2.0 — see [LICENSE](LICENSE).
