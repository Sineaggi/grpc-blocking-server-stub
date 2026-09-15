package routeguide;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The ThreadFactory is optional: with none supplied, bodies run on virtual threads on JDK 21+. */
class DefaultConstructorEndToEndTest {

  private static final class ThreadReportingRouteGuide
      extends RouteGuideBlockingGrpc.RouteGuideBlockingImplBase {
    @Override
    public Feature getFeature(Point request) {
      return Feature.newBuilder()
          .setName(String.valueOf(Thread.currentThread().isVirtual()))
          .setLocation(request)
          .build();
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
    String name = "default-ctor-" + System.nanoTime();
    server =
        InProcessServerBuilder.forName(name)
            .executor(serverExecutor)
            .addService(new ThreadReportingRouteGuide())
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
  void getFeature_withNoThreadFactorySupplied_runsOnAVirtualThread() {
    RouteGuideGrpc.RouteGuideBlockingStub client = RouteGuideGrpc.newBlockingStub(channel);
    Feature feature = client.getFeature(Point.getDefaultInstance());
    assertEquals("true", feature.getName());
  }
}
