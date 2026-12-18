package routeguide;

import io.github.sineaggi.grpc.bss.runtime.BlockingServerCall;
import io.grpc.StatusException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Executor;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class RouteGuideServer extends RouteGuideBlockingGrpc.RouteGuideBlockingImplBase {

  /**
   * @param executor runs each RPC body; typically {@code Executors.newVirtualThreadPerTaskExecutor()},
   *     owned (and closed) by the application
   */
  public RouteGuideServer(Executor executor) {
    super(executor);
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
  public Feature getFeature(Point request) {
    return features.stream()
        .filter(f -> f.getLocation().equals(request))
        .findFirst()
        .orElse(Feature.newBuilder().setName("Unknown").setLocation(request).build());
  }

  @Override
  public Iterator<Feature> listFeatures(Rectangle request) {
    Point lo = request.getLo();
    Point hi = request.getHi();
    List<Feature> inRange = new ArrayList<>();
    for (Feature feature : features) {
      Point p = feature.getLocation();
      if (p.getLatitude() >= lo.getLatitude()
          && p.getLatitude() <= hi.getLatitude()
          && p.getLongitude() >= lo.getLongitude()
          && p.getLongitude() <= hi.getLongitude()) {
        inRange.add(feature);
      }
    }
    return inRange.iterator();
  }

  @Override
  public RouteSummary recordRoute(BlockingServerCall<Point, ?> call) throws StatusException {
    int pointCount = 0;
    Point previous = null;
    int distance = 0;
    Point point;
    while ((point = call.read()) != null) {
      pointCount++;
      if (previous != null) {
        distance += Math.abs(point.getLatitude() - previous.getLatitude())
            + Math.abs(point.getLongitude() - previous.getLongitude());
      }
      previous = point;
    }
    return RouteSummary.newBuilder()
        .setPointCount(pointCount)
        .setDistance(distance)
        .build();
  }

  @Override
  public void routeChat(BlockingServerCall<RouteNote, RouteNote> call) throws StatusException {
    List<RouteNote> seen = new ArrayList<>();
    RouteNote note;
    while ((note = call.read()) != null) {
      for (RouteNote earlier : seen) {
        if (earlier.getLocation().equals(note.getLocation()) && !call.write(earlier)) {
          return; // the client canceled; nothing more to send
        }
      }
      seen.add(note);
    }
  }
}
