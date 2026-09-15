package routeguide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RouteGuideEndToEndTest {

  private Server server;
  private ManagedChannel channel;

  /**
   * grpc's own callback executor for the in-process server. JUnit closes it after {@code @AfterEach}
   * (or the test's own finally block) has shut the server down, so nothing is queued on it by then.
   */
  @AutoClose
  private final ExecutorService serverExecutor = Executors.newVirtualThreadPerTaskExecutor();

  @BeforeEach
  void start() throws Exception {
    String name = "route-guide-" + System.nanoTime();
    server =
        InProcessServerBuilder.forName(name)
            .executor(serverExecutor)
            .addService(new RouteGuideServer())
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
  void getFeature_unary_returnsKnownFeature() {
    RouteGuideGrpc.RouteGuideBlockingStub client = RouteGuideGrpc.newBlockingStub(channel);
    Feature feature =
        client.getFeature(Point.newBuilder().setLatitude(0).setLongitude(0).build());
    assertEquals("Origin", feature.getName());
  }

  @Test
  void listFeatures_serverStreaming_returnsFeaturesInRange() {
    RouteGuideGrpc.RouteGuideBlockingStub client = RouteGuideGrpc.newBlockingStub(channel);
    Iterator<Feature> features =
        client.listFeatures(
            Rectangle.newBuilder()
                .setLo(Point.newBuilder().setLatitude(0).setLongitude(0).build())
                .setHi(Point.newBuilder().setLatitude(10).setLongitude(10).build())
                .build());
    List<Feature> results = new ArrayList<>();
    features.forEachRemaining(results::add);
    assertEquals(2, results.size());
  }

  @Test
  void recordRoute_clientStreaming_returnsSummary() throws InterruptedException {
    RouteGuideGrpc.RouteGuideStub client = RouteGuideGrpc.newStub(channel);
    List<RouteSummary> responses = new ArrayList<>();
    CountDownLatch done = new CountDownLatch(1);
    StreamObserver<Point> requestObserver =
        client.recordRoute(
            new StreamObserver<RouteSummary>() {
              @Override
              public void onNext(RouteSummary value) {
                responses.add(value);
              }

              @Override
              public void onError(Throwable t) {
                done.countDown();
              }

              @Override
              public void onCompleted() {
                done.countDown();
              }
            });
    requestObserver.onNext(Point.newBuilder().setLatitude(0).setLongitude(0).build());
    requestObserver.onNext(Point.newBuilder().setLatitude(3).setLongitude(4).build());
    requestObserver.onCompleted();

    assertTrue(done.await(5, TimeUnit.SECONDS));
    assertEquals(1, responses.size());
    assertEquals(2, responses.get(0).getPointCount());
    assertEquals(7, responses.get(0).getDistance());
  }

  @Test
  void routeChat_bidi_echoesEarlierNotesAtSameLocation() throws InterruptedException {
    RouteGuideGrpc.RouteGuideStub client = RouteGuideGrpc.newStub(channel);
    List<RouteNote> responses = new ArrayList<>();
    CountDownLatch done = new CountDownLatch(1);
    Point p = Point.newBuilder().setLatitude(5).setLongitude(5).build();
    StreamObserver<RouteNote> requestObserver =
        client.routeChat(
            new StreamObserver<RouteNote>() {
              @Override
              public void onNext(RouteNote value) {
                responses.add(value);
              }

              @Override
              public void onError(Throwable t) {
                done.countDown();
              }

              @Override
              public void onCompleted() {
                done.countDown();
              }
            });
    requestObserver.onNext(RouteNote.newBuilder().setLocation(p).setMessage("first").build());
    requestObserver.onNext(RouteNote.newBuilder().setLocation(p).setMessage("second").build());
    requestObserver.onCompleted();

    assertTrue(done.await(5, TimeUnit.SECONDS));
    assertEquals(1, responses.size());
    assertEquals("first", responses.get(0).getMessage());
  }
}
