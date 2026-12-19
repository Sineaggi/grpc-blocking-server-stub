package routeguide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;

/**
 * Proves that an {@link Error} escaping a service override still resolves the RPC (rather than
 * hanging forever) and is still rethrown on the dispatched thread afterward, matching grpc-java's
 * own "close, then rethrow" pattern for a {@code Throwable}/{@code Error} that escapes application
 * code (see {@code ServerImpl.JumpToApplicationThreadServerStreamListener.internalClose} and {@code
 * ServerCallImpl.sendMessageInternal}'s {@code catch (Error e)}).
 */
class ErrorHandlingEndToEndTest {

  private static final class ThrowingRouteGuideServer
      extends RouteGuideBlockingGrpc.RouteGuideBlockingImplBase {

    ThrowingRouteGuideServer(ThreadFactory threadFactory) {
      super(Executors.newThreadPerTaskExecutor(threadFactory));
    }

    @Override
    public Feature getFeature(Point request) {
      throw new AssertionError("boom");
    }
  }

  /** Wraps a real ThreadFactory to capture whatever escapes each thread's run(), uncaught. */
  private static final class CapturingThreadFactory implements ThreadFactory {
    private final ThreadFactory delegate;
    final AtomicReference<Throwable> uncaught = new AtomicReference<>();
    final CountDownLatch uncaughtLatch = new CountDownLatch(1);

    CapturingThreadFactory(ThreadFactory delegate) {
      this.delegate = delegate;
    }

    @Override
    public Thread newThread(Runnable r) {
      Thread thread = delegate.newThread(r);
      if (thread != null) {
        thread.setUncaughtExceptionHandler(
            (t, e) -> {
              uncaught.set(e);
              uncaughtLatch.countDown();
            });
      }
      return thread;
    }
  }

  /**
   * grpc's own callback executor for the in-process server. JUnit closes it after
   * {@code @AfterEach} (or the test's own finally block) has shut the server down, so nothing is
   * queued on it by then.
   */
  @AutoClose
  private final ExecutorService serverExecutor = Executors.newVirtualThreadPerTaskExecutor();

  @Test
  void getFeature_throwsError_reportsUnknownAndStillPropagatesToUncaughtHandler() throws Exception {
    CapturingThreadFactory threadFactory = new CapturingThreadFactory(Thread.ofVirtual().factory());
    String name = "error-" + System.nanoTime();
    Server server =
        InProcessServerBuilder.forName(name)
            .executor(serverExecutor)
            .addService(new ThrowingRouteGuideServer(threadFactory))
            .build()
            .start();
    ManagedChannel channel = InProcessChannelBuilder.forName(name).build();
    try {
      RouteGuideGrpc.RouteGuideBlockingStub client = RouteGuideGrpc.newBlockingStub(channel);

      StatusRuntimeException e =
          assertThrows(
              StatusRuntimeException.class,
              () -> client.getFeature(Point.newBuilder().setLatitude(0).setLongitude(0).build()));
      assertEquals(Status.Code.UNKNOWN, e.getStatus().getCode());

      assertTrue(
          threadFactory.uncaughtLatch.await(5, TimeUnit.SECONDS),
          "the Error should still reach the dispatched thread's uncaught exception handler, not"
              + " be silently swallowed");
      assertInstanceOf(AssertionError.class, threadFactory.uncaught.get());
    } finally {
      channel.shutdownNow();
      server.shutdownNow();
      server.awaitTermination(5, TimeUnit.SECONDS);
    }
  }
}
