# grpc-blocking-server-stub

**Blocking server stubs for [gRPC Java](https://github.com/grpc/grpc-java), generated for
[virtual threads](https://openjdk.org/jeps/444).**

gRPC's generated Java server code comes in two flavors: an `ImplBase` you override with async,
`StreamObserver`-callback methods, or (as of grpc-java's newer "stub v2" work) a blocking style for
*clients*. There's no equivalent blocking style for the **server** side. grpc-bss fills that gap: a
`protoc` plugin that generates a second `*BlockingImplBase` per service, where every RPC — unary,
server-streaming, client-streaming, and bidi — is a plain, synchronous, exception-throwing Java method
that reads and returns values directly, with no `StreamObserver` in sight. Each blocking method body
runs on the `Executor` you supply to the base class's constructor — pass
`Executors.newVirtualThreadPerTaskExecutor()` and writing straightforward, sequential server code no
longer costs you a platform thread per in-flight call.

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

  public RouteGuideServer(Executor executor) {
    super(executor); // e.g. Executors.newVirtualThreadPerTaskExecutor(), owned by your application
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
trailers) survive intact; a `CancellationException` (e.g. from a canceled `StructuredTaskScope`) maps
to `Status.CANCELLED`; and any other unchecked exception maps through `Status.fromThrowable(e)` — which
falls back to `Status.UNKNOWN` with the exception as its cause, not a hardcoded `Status.INTERNAL` — so a
downstream `ServerInterceptor` can still remap it to something more specific. An `Error` gets the same
`Status.UNKNOWN` treatment, then is rethrown rather than swallowed — dispatching onto the executor's thread steps
outside grpc-java's own safety net around invoking a service method (which is what normally turns an
escaped `Error` into a real status instead of a hung RPC), so this restores that guarantee at the
dispatch boundary instead, the same "report, then rethrow" pattern grpc-java's own internals use.

Every override method's `throws` clause also permits `InterruptedException`, for the same reason as
`CancellationException`: it's caught and mapped to `Status.CANCELLED` too. This means you don't have to
hand-roll a `catch (InterruptedException e)` in every method that makes an interruptible blocking call of
its own (`Thread.sleep`, `BlockingQueue.take()`, a `StructuredTaskScope` join, etc.) just to convert it
into a proper canceled status — you can let it propagate.

## Cancellation

Cancellation is cooperative, exactly as in grpc-java: when the client cancels or the deadline expires,
grpc cancels the call's `Context`, and the handler's thread is **never interrupted**. What that means
for a running handler:

| Blocked in… | What happens |
|---|---|
| `call.read()` / `call.hasNext()` | throws `StatusException(CANCELLED)` — if the client had already half-closed, it instead drains what was received and then reports end of stream; the next `write()` shows the cancellation |
| `write()` | returns `false` (or throws `CANCELLED`) — on whichever thread is writing |
| a grpc call to another service | canceled automatically; it inherits the call's `Context` and deadline — on the handler's thread. `Context` is thread-local, so work you fork (e.g. `StructuredTaskScope` subtasks) needs `Context.current().wrap(...)` to carry it |
| anything else (`Thread.sleep`, JDBC, a non-grpc HTTP client, …) | runs to completion; the result is discarded |

For that last group, do what you would in any grpc-java service: check
`Context.current().isCancelled()` between steps, or hand the deadline to the library's own timeout:

```java
Deadline deadline = Context.current().getDeadline();
if (deadline != null) {
  statement.setQueryTimeout((int) Math.max(1, deadline.timeRemaining(TimeUnit.SECONDS)));
}
```

Interrupting instead would be unsafe as a default: interrupting a virtual thread blocked in socket I/O
*closes the socket*, so every canceled RPC caught mid-query would destroy a pooled database or HTTP
connection.

The server-streaming `Iterator` overload honors this for you: generated code stops pulling from your
iterator as soon as a write reports the call was canceled.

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
    overload. Unlike a raw grpc `StreamObserver`, which leaves synchronizing concurrent writers to
    the application, its `write()` (and so `BlockingServerCall.write()`) is safe to call from
    several threads at once, e.g. subtasks streaming results as they finish: writes are serialized,
    in whichever order the threads get their turn.
  - `BlockingCallDispatcher` — runs every RPC's blocking method body on the `Executor` passed to
    the generated base class's constructor, keeping grpc's request-handling thread free while the
    blocking implementation runs, and propagates the call's grpc `Context` (deadline, cancellation,
    values) onto it. See [Cancellation](#cancellation).

    The executor must run each task on another thread: grpc's thread is the one that delivers the
    messages, readiness and cancellation the handler waits on. One that runs the task on the calling
    thread (`Runnable::run`, Guava's `directExecutor()`, or a `ThreadPoolExecutor` with
    `CallerRunsPolicy`, which does so whenever it is full) is detected, and the call fails with
    `UNKNOWN` instead of deadlocking. Virtual threads are the intended fit; a fixed pool of platform
    threads caps concurrent calls at its size. The executor is yours to own and shut down — and a
    bounded executor that rejects when full (a `ThreadPoolExecutor`'s default `AbortPolicy`) is a
    way to limit concurrent calls: a rejected task fails the call with `UNAVAILABLE`.

    Only grpc `Context` crosses this boundary. A thread-local value — MDC, `SecurityContextHolder`
    in thread-local mode, a tracer not wired through grpc `Context`, etc. — is not visible inside a
    dispatched handler: the executor's threads don't carry your application's thread-locals.
    Propagate it yourself, for example with an executor that wraps each task.
  - `NotOverriddenException` — a stack-trace-free singleton sentinel used internally to detect an
    unoverridden method and fall back to `UNIMPLEMENTED`.
- **`examples/routeguide`** — the classic gRPC `route_guide` service implemented against the
  generated blocking stub (`RouteGuideServer`), plus real in-process end-to-end tests covering all
  four RPC shapes, the server-streaming writer overload, cancellation, and unimplemented-method
  behavior.
- **`examples/spring-boot`** — the same service as a Spring Boot application on Spring Boot's own
  gRPC starter (see [Spring Boot](#spring-boot)), tested over the network once per transport Spring
  gRPC supports: grpc-netty-shaded (`test`), grpc-netty (`testNetty`) and grpc-servlet-jakarta on
  Tomcat (`testServlet`), all sharing one set of tests in `testFixtures`.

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
[`grpcbss.example-conventions`](build-logic/src/main/kotlin/grpcbss.example-conventions.gradle.kts)
for the in-repo setup the examples use, which feeds the same fat jar to the plugin via `path`
instead of a published coordinate.

### Spring Boot

A generated service is a `BindableService`, so Spring Boot's gRPC starter
(`spring-boot-starter-grpc-server`, Spring Boot 4.2+) serves it like any other once it is a bean.
Hand it Boot's own `applicationTaskExecutor`:

```java
@Bean
RouteGuideService routeGuideService(@Qualifier("applicationTaskExecutor") Executor executor) {
  return new RouteGuideService(executor);
}
```

```properties
# applicationTaskExecutor starts a virtual thread per task.
spring.threads.virtual.enabled=true
# On shutdown: stop accepting calls, give in-flight ones this long, then cancel the rest...
spring.grpc.server.shutdown.grace-period=30s
# ...and interrupt any handler still running this long after that.
spring.task.execution.shutdown.await-termination=true
spring.task.execution.shutdown.await-termination-period=10s
```

The executor you pick decides how shutdown ends for a handler that ignores cancellation:

| Executor | Shutdown |
|---|---|
| `applicationTaskExecutor` with `await-termination` (above) | Bounded: the handler is interrupted once the period passes, which the runtime reports as `CANCELLED`. |
| `applicationTaskExecutor` without `await-termination` | Returns at once, leaving the handler running against an application context that is already closed. |
| An `ExecutorService` bean of your own (e.g. `Executors.newVirtualThreadPerTaskExecutor()`) | Spring closes it with `close()`, which waits for every handler to finish, with no time limit. |

A handler that does check cancellation stops when the grace period ends, without any interrupt.
Spring's `GrpcExceptionHandler` beans apply as usual: an exception thrown by the blocking method
reaches them even though it is thrown on the executor's thread.

On the servlet transport (`grpc-servlet-jakarta` with `spring-boot-starter-webmvc`, which also needs
`server.http2.enabled=true`), two things differ, both independent of this project:

- `spring.grpc.server.shutdown.grace-period` does not apply. The web server's graceful shutdown
  waits for in-flight calls instead, bounded by `spring.lifecycle.timeout-per-shutdown-phase`.
- Error statuses reach the client as `INTERNAL` ("unexpected EOS on empty DATA frame"), from a
  stock grpc-java service as much as from a blocking one.

[`examples/spring-boot`](examples/spring-boot) is a complete application, with tests covering all of
the above on each transport.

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
./gradlew check
```

Requires JDK 21+. This runs every module's tests, including `examples/routeguide`'s in-process
end-to-end tests and `examples/spring-boot`'s network tests on each transport (`test` alone skips
the `testNetty` and `testServlet` suites).

## Releasing

Releases are cut by GitHub Actions; the only manual step is publishing a GitHub Release.

1. Make sure `main` is green and contains everything the release should.
2. Tag the commit and push the tag: `git tag -a v0.3.0 -m v0.3.0 && git push origin v0.3.0`.
3. Optional rehearsal: run the **Release** workflow from the Actions tab with that tag and
   `publishing_type = USER_MANAGED`. It builds, signs and uploads exactly as the real run will,
   but stops at the Portal; drop the validated deployment at
   https://central.sonatype.com/publishing/deployments afterwards.
4. Draft a GitHub Release for the tag, write the notes, press **Publish release**. That event
   runs the **Release** workflow, which uploads with `AUTOMATIC` publishing: once Central's
   validation passes the artifacts go live (sync to repo1.maven.org takes up to ~30 minutes).

Every push to `main` also publishes `<next>-SNAPSHOT` (derived from the latest release tag, so
after `v0.3.0` it is `0.4.0-SNAPSHOT`) to `https://central.sonatype.com/repository/maven-snapshots/`.

Versions come from git: the build is `X.Y.Z` when HEAD carries exactly one `vX.Y.Z` tag and
`X.(Y+1).0-SNAPSHOT` otherwise, so nothing in the repository needs editing for a release.

If something goes wrong:

- **Central rejects the bundle** (the workflow fails at *Publish to Maven Central*): nothing
  shipped. Fix the problem, delete the GitHub Release and the tag, and publish the release again.
- **The workflow fails after Central accepted the bundle** (a runner hiccup during nmcp's wait):
  the artifacts are live and the job is merely red -- check the Portal, do not republish.
- **Tag on the wrong commit**: caught by the *Check the build derived the tag's version* step
  before anything is uploaded.
- **A snapshot publish fails**: nothing to clean up; the next push to `main` retries.

Credentials live in the repository's `central` GitHub environment (Central Portal token and the
PGP signing subkey) and reach Gradle as `ORG_GRADLE_PROJECT_*` environment variables, the same
property names a local `~/.gradle/gradle.properties` would use. Locally, `./gradlew
nmcpPublishAggregationToCentralPortal` still stages a `USER_MANAGED` deployment for manual review.

## License

Apache License 2.0 — see [LICENSE](LICENSE).
