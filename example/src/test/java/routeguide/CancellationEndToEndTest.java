package routeguide;

import static org.junit.jupiter.api.Assertions.assertTrue;

import io.grpc.BindableService;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.ClientCallStreamObserver;
import io.grpc.stub.ClientResponseObserver;
import java.util.Iterator;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** How a client cancellation reaches the generated blocking handlers, through real grpc. */
class CancellationEndToEndTest {

  private Server server;
  private ManagedChannel channel;

  private void start(BindableService service) throws Exception {
    String name = InProcessServerBuilder.generateName();
    server =
        InProcessServerBuilder.forName(name)
            .executor(Executors.newVirtualThreadPerTaskExecutor())
            .addService(service)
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

  /** Subscribes with auto flow control, counts responses, and hands back the call to cancel. */
  private ClientCallStreamObserver<Rectangle> listFeatures(CountDownLatch received) {
    AtomicReference<ClientCallStreamObserver<Rectangle>> requestStream = new AtomicReference<>();
    RouteGuideGrpc.newStub(channel)
        .listFeatures(
            Rectangle.getDefaultInstance(),
            new ClientResponseObserver<Rectangle, Feature>() {
              @Override
              public void beforeStart(ClientCallStreamObserver<Rectangle> stream) {
                requestStream.set(stream);
              }

              @Override
              public void onNext(Feature value) {
                received.countDown();
              }

              @Override
              public void onError(Throwable t) {}

              @Override
              public void onCompleted() {}
            });
    return requestStream.get();
  }

  @Test
  void iteratorOverload_stopsPullingFromTheIteratorOnceTheClientCancels() throws Exception {
    AtomicLong nextCalls = new AtomicLong();
    AtomicBoolean stop = new AtomicBoolean();
    start(
        new RouteGuideBlockingGrpc.RouteGuideBlockingImplBase(Thread.ofVirtual().factory()) {
          @Override
          public Iterator<Feature> listFeatures(Rectangle request) {
            // Endless and deaf to interrupts, like a CPU-bound generator or a slow cursor.
            return new Iterator<>() {
              @Override
              public boolean hasNext() {
                return !stop.get();
              }

              @Override
              public Feature next() {
                long end = System.nanoTime() + 2_000_000;
                while (System.nanoTime() < end) {
                  Thread.onSpinWait();
                }
                nextCalls.incrementAndGet();
                return Feature.getDefaultInstance();
              }
            };
          }
        });
    try {
      CountDownLatch received = new CountDownLatch(10);
      ClientCallStreamObserver<Rectangle> call = listFeatures(received);
      assertTrue(received.await(5, TimeUnit.SECONDS), "should have streamed some features");

      call.cancel("client gave up", null);

      // Each next() takes 2ms, so a drained iterator never goes 100ms without advancing.
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      boolean stopped = false;
      while (!stopped && System.nanoTime() < deadline) {
        long before = nextCalls.get();
        Thread.sleep(100);
        stopped = nextCalls.get() == before;
      }
      assertTrue(stopped, "the iterator must not be drained after cancellation");
    } finally {
      stop.set(true);
    }
  }
}
