package routeguide.springboot;

import java.util.Iterator;
import java.util.List;
import routeguide.Feature;
import routeguide.Point;
import routeguide.Rectangle;

/** A fixed handful of features. */
public final class InMemoryFeatureRepository implements FeatureRepository {

  private final List<Feature> features =
      List.of(
          feature("Patriots Path, Mendham, NJ 07945, USA", 407838351, -746143763),
          feature("101 New Jersey 10, Whippany, NJ 07981, USA", 408122808, -743999179),
          feature("U.S. 6, Shohola, PA 18458, USA", 413628156, -749015468));

  private static Feature feature(String name, int latitude, int longitude) {
    return Feature.newBuilder()
        .setName(name)
        .setLocation(Point.newBuilder().setLatitude(latitude).setLongitude(longitude))
        .build();
  }

  @Override
  public Feature find(Point location) {
    return features.stream()
        .filter(f -> f.getLocation().equals(location))
        .findFirst()
        .orElseGet(() -> Feature.newBuilder().setLocation(location).build());
  }

  @Override
  public Iterator<Feature> within(Rectangle area) {
    int left = Math.min(area.getLo().getLongitude(), area.getHi().getLongitude());
    int right = Math.max(area.getLo().getLongitude(), area.getHi().getLongitude());
    int bottom = Math.min(area.getLo().getLatitude(), area.getHi().getLatitude());
    int top = Math.max(area.getLo().getLatitude(), area.getHi().getLatitude());
    return features.stream()
        .filter(
            f -> {
              Point p = f.getLocation();
              return p.getLongitude() >= left
                  && p.getLongitude() <= right
                  && p.getLatitude() >= bottom
                  && p.getLatitude() <= top;
            })
        .iterator();
  }
}
