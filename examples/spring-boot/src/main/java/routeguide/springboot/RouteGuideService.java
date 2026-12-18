package routeguide.springboot;

import io.github.sineaggi.grpc.bss.runtime.BlockingResponseWriter;
import io.github.sineaggi.grpc.bss.runtime.BlockingServerCall;
import io.grpc.StatusException;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import routeguide.Feature;
import routeguide.Point;
import routeguide.Rectangle;
import routeguide.RouteGuideBlockingGrpc;
import routeguide.RouteNote;
import routeguide.RouteSummary;

/**
 * The route guide, written as plain blocking code. Spring gRPC registers it like any other
 * {@code BindableService} bean.
 *
 * <p>Invalid coordinates are reported by throwing {@link IllegalArgumentException}; the {@code
 * GrpcExceptionHandler} in {@link RouteGuideApplication} turns that into {@code INVALID_ARGUMENT},
 * even though the exception is thrown on the RPC body's own thread rather than one of grpc's.
 */
public final class RouteGuideService extends RouteGuideBlockingGrpc.RouteGuideBlockingImplBase {

  private final FeatureRepository features;
  private final ConcurrentMap<Point, List<RouteNote>> notesByLocation = new ConcurrentHashMap<>();

  public RouteGuideService(Executor executor, FeatureRepository features) {
    super(executor);
    this.features = features;
  }

  @Override
  public Feature getFeature(Point request) throws StatusException, InterruptedException {
    checkValid(request);
    return features.find(request);
  }

  @Override
  public void listFeatures(Rectangle request, BlockingResponseWriter<Feature> writer)
      throws StatusException, InterruptedException {
    checkValid(request.getLo());
    checkValid(request.getHi());
    Iterator<Feature> it = features.within(request);
    while (it.hasNext()) {
      if (!writer.write(it.next())) {
        return; // the client canceled; stop reading from the repository
      }
    }
  }

  @Override
  public RouteSummary recordRoute(BlockingServerCall<Point, ?> call)
      throws StatusException, InterruptedException {
    long start = System.nanoTime();
    int points = 0;
    int named = 0;
    Point point;
    while ((point = call.read()) != null) {
      checkValid(point);
      points++;
      if (!features.find(point).getName().isEmpty()) {
        named++;
      }
    }
    return RouteSummary.newBuilder()
        .setPointCount(points)
        .setFeatureCount(named)
        .setElapsedTime((int) TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start))
        .build();
  }

  /** Replies to each note with every note sent earlier for the same location. */
  @Override
  public void routeChat(BlockingServerCall<RouteNote, RouteNote> call)
      throws StatusException, InterruptedException {
    RouteNote note;
    while ((note = call.read()) != null) {
      List<RouteNote> earlier =
          notesByLocation.computeIfAbsent(note.getLocation(), k -> new CopyOnWriteArrayList<>());
      for (RouteNote previous : earlier) {
        if (!call.write(previous)) {
          return;
        }
      }
      earlier.add(note);
    }
  }

  private static void checkValid(Point point) {
    if (Math.abs(point.getLatitude()) > 900_000_000) {
      throw new IllegalArgumentException("latitude must be within 90 degrees of the equator");
    }
    if (Math.abs(point.getLongitude()) > 1_800_000_000) {
      throw new IllegalArgumentException("longitude must be within 180 degrees of the meridian");
    }
  }
}
