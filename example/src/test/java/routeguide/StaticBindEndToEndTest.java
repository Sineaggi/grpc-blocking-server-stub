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
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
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

  private Server server;
  private ManagedChannel channel;

  @BeforeEach
  void start() throws Exception {
    String name = "static-bind-" + System.nanoTime();
    server =
        InProcessServerBuilder.forName(name)
            .executor(Executors.newVirtualThreadPerTaskExecutor())
            .addService(
                RouteGuideBlockingGrpc.bindService(
                    new PlainRouteGuide(), Thread.ofVirtual().factory()))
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
    Feature feature =
        client.getFeature(Point.newBuilder().setLatitude(1).setLongitude(2).build());
    assertEquals("plain", feature.getName());
  }

  @Test
  void listFeatures_leftAsInterfaceDefault_isUnimplemented() {
    RouteGuideGrpc.RouteGuideBlockingStub client = RouteGuideGrpc.newBlockingStub(channel);
    Iterator<Feature> features = client.listFeatures(Rectangle.getDefaultInstance());
    StatusRuntimeException e = assertThrows(StatusRuntimeException.class, features::next);
    assertEquals(Status.Code.UNIMPLEMENTED, e.getStatus().getCode());
    assertEquals(
        "Method routeguide.RouteGuide/ListFeatures is unimplemented", e.getStatus().getDescription());
  }
}
