package routeguide.springboot;

import java.util.Iterator;
import routeguide.Feature;
import routeguide.Point;
import routeguide.Rectangle;

/**
 * Where features come from. Implementations are free to block (a JDBC query, a call to another
 * service): every RPC body runs on its own virtual thread, so a blocked lookup parks that thread
 * and nothing else.
 */
public interface FeatureRepository {

  /** The feature at {@code location}, or a feature with an empty name if there is none. */
  Feature find(Point location) throws InterruptedException;

  /** The features inside {@code area}, produced lazily. */
  Iterator<Feature> within(Rectangle area) throws InterruptedException;
}
