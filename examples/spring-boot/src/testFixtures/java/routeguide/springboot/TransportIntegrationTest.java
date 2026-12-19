package routeguide.springboot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.grpc.CallOptions;
import io.grpc.ClientCall;
import io.grpc.Context;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.grpc.server.lifecycle.GrpcServerLifecycle;
import routeguide.Feature;
import routeguide.Point;
import routeguide.Rectangle;
import routeguide.RouteGuideGrpc;
import routeguide.RouteNote;
import routeguide.RouteSummary;

/**
 * Runs {@link RouteGuideApplication} on a random port and calls it over the network. Each test
 * suite subclasses this with exactly one gRPC transport on its runtime classpath, so the same tests
 * cover every transport Spring gRPC supports.
 */
public abstract class TransportIntegrationTest {

  protected enum Transport {
    NETTY_SHADED,
    NETTY,
    SERVLET
  }

  private static final String SERVLET_ERRORS =
      "On grpc-servlet under Spring MVC, every error status reaches the client as INTERNAL "
          + "(\"unexpected EOS on empty DATA frame\"), from a stock grpc-java service too";

  private static final String SERVLET_SHUTDOWN =
      "On a servlet container the web server's graceful shutdown applies, not "
          + "spring.grpc.server.shutdown.grace-period: it waits for in-flight requests";

  private static final Point KNOWN = point(407838351, -746143763);

  protected abstract Transport transport();

  private ConfigurableApplicationContext app;
  private ManagedChannel channel;
  private ControllableFeatureRepository features;

  @AfterEach
  void tearDown() throws InterruptedException {
    if (channel != null) {
      channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }
    if (app != null) {
      app.close();
    }
  }

  /**
   * Starts the application with {@code properties} as command-line arguments: unlike {@code
   * SpringApplicationBuilder.properties}, which only sets defaults, they take precedence over the
   * application's own {@code application.properties}.
   */
  private void start(String... properties) {
    List<String> args = new ArrayList<>(List.of("--spring.grpc.server.port=0", "--server.port=0"));
    for (String property : properties) {
      args.add("--" + property);
    }
    app =
        new SpringApplicationBuilder(
                RouteGuideApplication.class, ControllableRepositoryConfiguration.class)
            .run(args.toArray(new String[0]));
    features = app.getBean(ControllableFeatureRepository.class);
    int port =
        transport() == Transport.SERVLET
            ? app.getEnvironment().getRequiredProperty("local.server.port", Integer.class)
            : app.getBean(GrpcServerLifecycle.class).getPort();
    channel =
        Grpc.newChannelBuilderForAddress("localhost", port, InsecureChannelCredentials.create())
            .build();
  }

  private RouteGuideGrpc.RouteGuideBlockingStub blockingStub() {
    return RouteGuideGrpc.newBlockingStub(channel);
  }

  private static Point point(int latitude, int longitude) {
    return Point.newBuilder().setLatitude(latitude).setLongitude(longitude).build();
  }

  /** Closes the application on another thread; completes with how long that took. */
  private CompletableFuture<Duration> closeAsync() {
    return CompletableFuture.supplyAsync(
        () -> {
          long start = System.nanoTime();
          app.close();
          return Duration.ofNanos(System.nanoTime() - start);
        });
  }

  /** A lookup that waits until its call is canceled, then reports that it saw it. */
  private static ControllableFeatureRepository.Lookup waitForCancellation(
      CountDownLatch entered, CountDownLatch sawCancel, AtomicBoolean interrupted) {
    return location -> {
      entered.countDown();
      Context context = Context.current();
      try {
        while (!context.isCancelled()) {
          Thread.sleep(5);
        }
      } catch (InterruptedException e) {
        interrupted.set(true);
        throw e;
      }
      sawCancel.countDown();
      throw Status.CANCELLED.withDescription("saw the cancellation").asRuntimeException();
    };
  }

  private static Status.Code codeOf(ExecutionException e) {
    assertThat(e.getCause()).isInstanceOf(StatusRuntimeException.class);
    return ((StatusRuntimeException) e.getCause()).getStatus().getCode();
  }

  @Test
  void everyCallShape_works_andRunsItsBodyOnAVirtualThread() throws Exception {
    start();

    assertThat(blockingStub().getFeature(KNOWN).getName()).startsWith("Patriots Path");
    assertThat(features.lastCaller.isVirtual()).isTrue();

    Iterator<Feature> listed =
        blockingStub()
            .listFeatures(
                Rectangle.newBuilder()
                    .setLo(point(400000000, -750000000))
                    .setHi(point(420000000, -730000000))
                    .build());
    int count = 0;
    while (listed.hasNext()) {
      listed.next();
      count++;
    }
    assertThat(count).isEqualTo(3);
    assertThat(features.lastCaller.isVirtual()).isTrue();

    features.lastCaller = null;
    CompletableFuture<RouteSummary> summary = new CompletableFuture<>();
    StreamObserver<Point> route = RouteGuideGrpc.newStub(channel).recordRoute(completing(summary));
    route.onNext(KNOWN);
    route.onNext(point(1, 1));
    route.onCompleted();
    assertThat(summary.get(5, TimeUnit.SECONDS).getPointCount()).isEqualTo(2);
    assertThat(summary.get().getFeatureCount()).isEqualTo(1);
    assertThat(features.lastCaller.isVirtual()).isTrue();

    List<String> replies = new ArrayList<>();
    CompletableFuture<Void> chatDone = new CompletableFuture<>();
    StreamObserver<RouteNote> chat =
        RouteGuideGrpc.newStub(channel)
            .routeChat(
                new StreamObserver<>() {
                  @Override
                  public void onNext(RouteNote note) {
                    synchronized (replies) {
                      replies.add(note.getMessage());
                    }
                  }

                  @Override
                  public void onError(Throwable t) {
                    chatDone.completeExceptionally(t);
                  }

                  @Override
                  public void onCompleted() {
                    chatDone.complete(null);
                  }
                });
    chat.onNext(RouteNote.newBuilder().setLocation(KNOWN).setMessage("first").build());
    chat.onNext(RouteNote.newBuilder().setLocation(KNOWN).setMessage("second").build());
    chat.onCompleted();
    chatDone.get(5, TimeUnit.SECONDS);
    assertThat(replies).containsExactly("first");
  }

  @Test
  void anExceptionThrownByTheService_isMappedBySpringsGrpcExceptionHandler() {
    assumeTrue(transport() != Transport.SERVLET, SERVLET_ERRORS);
    start();

    assertThatThrownBy(() -> blockingStub().getFeature(point(1_000_000_000, 0)))
        .isInstanceOfSatisfying(
            StatusRuntimeException.class,
            e -> {
              assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT);
              assertThat(e.getStatus().getDescription()).startsWith("latitude must be");
            });
  }

  @Test
  void gracefulShutdown_letsAnInFlightCallFinish_andRefusesNewCalls() throws Exception {
    start("spring.grpc.server.shutdown.grace-period=10s");
    CountDownLatch entered = new CountDownLatch(1);
    features.lookup =
        location -> {
          entered.countDown();
          Thread.sleep(1000);
          return Feature.newBuilder().setName("slow").build();
        };
    CompletableFuture<Feature> inFlight =
        CompletableFuture.supplyAsync(() -> blockingStub().getFeature(KNOWN));
    assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

    CompletableFuture<Duration> closing = closeAsync();
    Thread.sleep(200);
    assertThatThrownBy(
            () -> blockingStub().withDeadlineAfter(2, TimeUnit.SECONDS).getFeature(KNOWN))
        .isInstanceOfSatisfying(
            StatusRuntimeException.class,
            e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE));

    assertThat(inFlight.get(10, TimeUnit.SECONDS).getName()).isEqualTo("slow");
    assertThat(closing.get(15, TimeUnit.SECONDS)).isLessThan(Duration.ofSeconds(8));
  }

  @Test
  void gracePeriodExpiry_cancelsACallStillRunning_withoutInterruptingItsThread() throws Exception {
    assumeTrue(transport() != Transport.SERVLET, SERVLET_SHUTDOWN);
    start("spring.grpc.server.shutdown.grace-period=300ms");
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch sawCancel = new CountDownLatch(1);
    AtomicBoolean interrupted = new AtomicBoolean();
    features.lookup = waitForCancellation(entered, sawCancel, interrupted);
    CompletableFuture<Feature> inFlight =
        CompletableFuture.supplyAsync(() -> blockingStub().getFeature(KNOWN));
    assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

    assertThat(closeAsync().get(15, TimeUnit.SECONDS)).isLessThan(Duration.ofSeconds(5));
    assertThat(sawCancel.await(2, TimeUnit.SECONDS)).isTrue();
    assertThat(interrupted).isFalse();
    ExecutionException failure =
        catchThrowableOfType(ExecutionException.class, () -> inFlight.get(5, TimeUnit.SECONDS));
    // Whichever reaches the client first: the stream's reset or the connection's close.
    assertThat(codeOf(failure)).isIn(Status.Code.CANCELLED, Status.Code.UNAVAILABLE);
  }

  @Test
  void aHandlerThatIgnoresCancellation_isInterruptedOnceTheAwaitTerminationPeriodPasses()
      throws Exception {
    assumeTrue(transport() != Transport.SERVLET, SERVLET_SHUTDOWN);
    start(
        "spring.grpc.server.shutdown.grace-period=300ms",
        "spring.task.execution.shutdown.await-termination-period=1s");
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch interrupted = new CountDownLatch(1);
    features.lookup =
        location -> {
          entered.countDown();
          long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
          try {
            while (System.nanoTime() < until) {
              Thread.sleep(5);
            }
          } catch (InterruptedException e) {
            interrupted.countDown();
            throw e;
          }
          return Feature.getDefaultInstance();
        };
    // The call fails once the application closes under it; only the handler's side is checked.
    CompletableFuture<?> unused =
        CompletableFuture.runAsync(() -> blockingStub().getFeature(KNOWN));
    assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

    assertThat(closeAsync().get(30, TimeUnit.SECONDS)).isLessThan(Duration.ofSeconds(10));
    // close() interrupts the handler's thread and returns without waiting for it to react.
    assertThat(interrupted.await(2, TimeUnit.SECONDS)).isTrue();
  }

  @Test
  void aSlowClient_parksTheWriter_andCancelingReleasesIt() throws Exception {
    start();
    String payload = "x".repeat(16 * 1024);
    AtomicInteger produced = new AtomicInteger();
    AtomicReference<Thread> producer = new AtomicReference<>();
    features.listing =
        () ->
            new Iterator<>() {
              @Override
              public boolean hasNext() {
                return true;
              }

              @Override
              public Feature next() {
                producer.set(Thread.currentThread());
                produced.incrementAndGet();
                return Feature.newBuilder().setName(payload).build();
              }
            };

    ClientCall<Rectangle, Feature> call =
        channel.newCall(RouteGuideGrpc.getListFeaturesMethod(), CallOptions.DEFAULT);
    call.start(new ClientCall.Listener<>() {}, new Metadata());
    call.request(1);
    call.sendMessage(Rectangle.getDefaultInstance());
    call.halfClose();

    int last = -1;
    int unchangedPolls = 0;
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (unchangedPolls < 10 && System.nanoTime() < deadline) {
      Thread.sleep(50);
      int now = produced.get();
      // Nothing produced yet means the call hasn't reached the handler (a servlet container
      // initializes lazily on its first request), not that the writer has parked.
      unchangedPolls = now > 0 && now == last ? unchangedPolls + 1 : 0;
      last = now;
    }
    // Flow control stops the writer after the transport's buffers fill, not after one message.
    assertThat(last).isBetween(1, 2_000);
    assertThat(producer.get().isAlive()).isTrue();

    call.cancel("the client gives up", null);
    producer.get().join(Duration.ofSeconds(3));
    assertThat(producer.get().isAlive()).isFalse();
  }

  @Test
  void aDeadline_reachesTheHandlerAsCancellation_withoutAnInterrupt() throws Exception {
    start();
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch sawCancel = new CountDownLatch(1);
    AtomicBoolean interrupted = new AtomicBoolean();
    // The first request can be slow (a servlet container initializes lazily); keep it out of the
    // deadline's budget so the handler is certain to be running when the deadline passes.
    blockingStub().getFeature(KNOWN);
    features.lookup = waitForCancellation(entered, sawCancel, interrupted);

    assertThatThrownBy(
            () -> blockingStub().withDeadlineAfter(300, TimeUnit.MILLISECONDS).getFeature(KNOWN))
        .isInstanceOfSatisfying(
            StatusRuntimeException.class,
            e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.DEADLINE_EXCEEDED));
    assertThat(entered.await(0, TimeUnit.SECONDS)).as("the handler started").isTrue();
    assertThat(sawCancel.await(2, TimeUnit.SECONDS)).isTrue();
    assertThat(interrupted).isFalse();
  }

  private static <T> StreamObserver<T> completing(CompletableFuture<T> result) {
    return new StreamObserver<>() {
      @Override
      public void onNext(T value) {
        result.complete(value);
      }

      @Override
      public void onError(Throwable t) {
        result.completeExceptionally(t);
      }

      @Override
      public void onCompleted() {}
    };
  }
}
