package routeguide.springboot;

import java.util.Iterator;
import java.util.function.Supplier;
import routeguide.Feature;
import routeguide.Point;
import routeguide.Rectangle;

/**
 * A {@link FeatureRepository} whose behavior each test sets: slow, waiting for cancellation,
 * ignoring it, or producing features without end. Defaults to the application's real data.
 */
public final class ControllableFeatureRepository implements FeatureRepository {

  @FunctionalInterface
  public interface Lookup {
    Feature find(Point location) throws InterruptedException;
  }

  private final InMemoryFeatureRepository real = new InMemoryFeatureRepository();

  public volatile Lookup lookup = real::find;
  public volatile Supplier<Iterator<Feature>> listing;
  public volatile Thread lastCaller;

  @Override
  public Feature find(Point location) throws InterruptedException {
    lastCaller = Thread.currentThread();
    return lookup.find(location);
  }

  @Override
  public Iterator<Feature> within(Rectangle area) {
    lastCaller = Thread.currentThread();
    Supplier<Iterator<Feature>> custom = listing;
    return custom != null ? custom.get() : real.within(area);
  }
}
