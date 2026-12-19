package routeguide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A class that implements the generated interface without extending the base class, registered
 * through the static bindService -- the freedom upstream's AsyncService + bindService(AsyncService)
 * gives async implementations.
 */
class StaticBindEndToEndTest {

  private static final class PlainRouteGuide implements RouteGuideBlockingGrpc.BlockingService {
    @Override
    public Feature getFeature(Point request) {
      return Feature.newBuilder().setName("plain").setLocation(request).build();
    }
  }

  /**
   * Reports the thread its body ran on, so the one-arg bindService can be shown to apply
   * BlockingCallDispatcher's default factory rather than grpc's own executor.
   */
  private static final class ThreadReportingRouteGuide
      implements RouteGuideBlockingGrpc.BlockingService {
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
    String name = "static-bind-" + System.nanoTime();
    server =
        InProcessServerBuilder.forName(name)
            .executor(serverExecutor)
            .addService(
                RouteGuideBlockingGrpc.bindService(
                    new PlainRouteGuide(), Executors.newVirtualThreadPerTaskExecutor()))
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
  void getFeature_implementedOnAPlainClass_isServed() {
    RouteGuideGrpc.RouteGuideBlockingStub client = RouteGuideGrpc.newBlockingStub(channel);
    Feature feature = client.getFeature(Point.newBuilder().setLatitude(1).setLongitude(2).build());
    assertEquals("plain", feature.getName());
  }

  @Test
  void getFeature_boundWithoutAnExecutor_isServedOnAVirtualThread() throws Exception {
    // The executor-free overload, mirroring upstream's static bindService(AsyncService)
    // arity: with none supplied the dispatcher defaults to virtual threads on JDK 21+.
    String name = "static-bind-default-" + System.nanoTime();
    Server defaultServer =
        InProcessServerBuilder.forName(name)
            // Deliberately not a virtual-thread executor: grpc's own callbacks must run on a
            // platform thread (here, the calling thread) so that the body observing isVirtual()
            // proves the dispatcher moved it, not the server executor.
            .directExecutor()
            .addService(RouteGuideBlockingGrpc.bindService(new ThreadReportingRouteGuide()))
            .build()
            .start();
    ManagedChannel defaultChannel = InProcessChannelBuilder.forName(name).build();
    try {
      Feature feature =
          RouteGuideGrpc.newBlockingStub(defaultChannel).getFeature(Point.getDefaultInstance());
      assertEquals("true", feature.getName());
    } finally {
      defaultChannel.shutdownNow();
      defaultServer.shutdownNow();
      defaultServer.awaitTermination(5, TimeUnit.SECONDS);
    }
  }

  @Test
  void listFeatures_leftAsInterfaceDefault_isUnimplemented() {
    RouteGuideGrpc.RouteGuideBlockingStub client = RouteGuideGrpc.newBlockingStub(channel);
    Iterator<Feature> features = client.listFeatures(Rectangle.getDefaultInstance());
    StatusRuntimeException e = assertThrows(StatusRuntimeException.class, features::next);
    assertEquals(Status.Code.UNIMPLEMENTED, e.getStatus().getCode());
    assertEquals(
        "Method routeguide.RouteGuide/ListFeatures is unimplemented",
        e.getStatus().getDescription());
  }
}
