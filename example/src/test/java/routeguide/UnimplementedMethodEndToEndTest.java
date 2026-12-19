package routeguide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import java.util.Iterator;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UnimplementedMethodEndToEndTest {

  private static final class EmptyRouteGuideServer
      extends RouteGuideBlockingGrpc.RouteGuideBlockingImplBase {

    EmptyRouteGuideServer() {
      super(Executors.newVirtualThreadPerTaskExecutor());
    }
  }

  private Server server;
  private ManagedChannel channel;

  /**
   * grpc's own callback executor for the in-process server. JUnit closes it after
   * {@code @AfterEach} (or the test's own finally block) has shut the server down, so nothing is
   * queued on it by then.
   */
  @AutoClose
  private final ExecutorService serverExecutor = Executors.newVirtualThreadPerTaskExecutor();

  @BeforeEach
  void start() throws Exception {
    String name = "unimplemented-" + System.nanoTime();
    server =
        InProcessServerBuilder.forName(name)
            .executor(serverExecutor)
            .addService(new EmptyRouteGuideServer())
            .build()
            .start();
    channel = InProcessChannelBuilder.forName(name).build();
  }

  @AfterEach
  void stop() throws Exception {
    channel.shutdownNow();
    server.shutdownNow();
    server.awaitTermination(5, TimeUnit.SECONDS);
  }

  @Test
  void getFeature_unary_notOverridden_returnsUnimplemented() {
    RouteGuideGrpc.RouteGuideBlockingStub client = RouteGuideGrpc.newBlockingStub(channel);
    StatusRuntimeException e =
        assertThrows(
            StatusRuntimeException.class,
            () -> client.getFeature(Point.newBuilder().setLatitude(0).setLongitude(0).build()));
    assertEquals(Status.Code.UNIMPLEMENTED, e.getStatus().getCode());
    assertEquals(
        "Method routeguide.RouteGuide/GetFeature is unimplemented", e.getStatus().getDescription());
  }

  @Test
  void listFeatures_serverStreaming_notOverridden_returnsUnimplemented() {
    RouteGuideGrpc.RouteGuideBlockingStub client = RouteGuideGrpc.newBlockingStub(channel);
    Iterator<Feature> features =
        client.listFeatures(
            Rectangle.newBuilder()
                .setLo(Point.newBuilder().setLatitude(0).setLongitude(0).build())
                .setHi(Point.newBuilder().setLatitude(10).setLongitude(10).build())
                .build());
    StatusRuntimeException e = assertThrows(StatusRuntimeException.class, features::next);
    assertEquals(Status.Code.UNIMPLEMENTED, e.getStatus().getCode());
    assertEquals(
        "Method routeguide.RouteGuide/ListFeatures is unimplemented",
        e.getStatus().getDescription());
  }

  @Test
  void recordRoute_clientStreaming_notOverridden_returnsUnimplemented()
      throws InterruptedException {
    RouteGuideGrpc.RouteGuideStub client = RouteGuideGrpc.newStub(channel);
    AtomicReference<Throwable> error = new AtomicReference<>();
    CountDownLatch done = new CountDownLatch(1);
    StreamObserver<Point> requestObserver =
        client.recordRoute(
            new StreamObserver<RouteSummary>() {
              @Override
              public void onNext(RouteSummary value) {}

              @Override
              public void onError(Throwable t) {
                error.set(t);
                done.countDown();
              }

              @Override
              public void onCompleted() {
                done.countDown();
              }
            });
    requestObserver.onNext(Point.newBuilder().setLatitude(0).setLongitude(0).build());
    requestObserver.onCompleted();

    assertTrue(done.await(5, TimeUnit.SECONDS));
    StatusRuntimeException e = (StatusRuntimeException) error.get();
    assertEquals(Status.Code.UNIMPLEMENTED, e.getStatus().getCode());
    assertEquals(
        "Method routeguide.RouteGuide/RecordRoute is unimplemented",
        e.getStatus().getDescription());
  }

  @Test
  void routeChat_bidi_notOverridden_returnsUnimplemented() throws InterruptedException {
    RouteGuideGrpc.RouteGuideStub client = RouteGuideGrpc.newStub(channel);
    AtomicReference<Throwable> error = new AtomicReference<>();
    CountDownLatch done = new CountDownLatch(1);
    StreamObserver<RouteNote> requestObserver =
        client.routeChat(
            new StreamObserver<RouteNote>() {
              @Override
              public void onNext(RouteNote value) {}

              @Override
              public void onError(Throwable t) {
                error.set(t);
                done.countDown();
              }

              @Override
              public void onCompleted() {
                done.countDown();
              }
            });
    Point p = Point.newBuilder().setLatitude(5).setLongitude(5).build();
    requestObserver.onNext(RouteNote.newBuilder().setLocation(p).setMessage("first").build());
    requestObserver.onCompleted();

    assertTrue(done.await(5, TimeUnit.SECONDS));
    StatusRuntimeException e = (StatusRuntimeException) error.get();
    assertEquals(Status.Code.UNIMPLEMENTED, e.getStatus().getCode());
    assertEquals(
        "Method routeguide.RouteGuide/RouteChat is unimplemented", e.getStatus().getDescription());
  }
}
