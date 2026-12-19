package routeguide;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.sineaggi.grpc.bss.runtime.BlockingServerCall;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.StatusException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WriteOverloadEndToEndTest {

  private static final class WriterStyleRouteGuideServer
      extends RouteGuideBlockingGrpc.RouteGuideBlockingImplBase {

    WriterStyleRouteGuideServer() {
      super(Executors.newVirtualThreadPerTaskExecutor());
    }

    private final List<Feature> features =
        List.of(
            Feature.newBuilder()
                .setName("Origin")
                .setLocation(Point.newBuilder().setLatitude(0).setLongitude(0).build())
                .build(),
            Feature.newBuilder()
                .setName("Nearby")
                .setLocation(Point.newBuilder().setLatitude(5).setLongitude(5).build())
                .build(),
            Feature.newBuilder()
                .setName("FarAway")
                .setLocation(Point.newBuilder().setLatitude(50).setLongitude(50).build())
                .build());

    @Override
    public void listFeatures(Rectangle request, BlockingServerCall<?, Feature> call)
        throws StatusException {
      Point lo = request.getLo();
      Point hi = request.getHi();
      for (Feature feature : features) {
        Point p = feature.getLocation();
        if (p.getLatitude() >= lo.getLatitude()
            && p.getLatitude() <= hi.getLatitude()
            && p.getLongitude() >= lo.getLongitude()
            && p.getLongitude() <= hi.getLongitude()) {
          call.write(feature);
        }
      }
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
    String name = "write-overload-" + System.nanoTime();
    server =
        InProcessServerBuilder.forName(name)
            .executor(serverExecutor)
            .addService(new WriterStyleRouteGuideServer())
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
  void listFeatures_writeOverload_returnsSameFeaturesAsIteratorOverload() {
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
    assertEquals("Origin", results.get(0).getName());
    assertEquals("Nearby", results.get(1).getName());
  }
}
