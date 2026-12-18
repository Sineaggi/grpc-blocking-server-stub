package routeguide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.sineaggi.grpc.bss.runtime.BlockingResponseWriter;
import io.github.sineaggi.grpc.bss.runtime.BlockingServerCall;
import io.grpc.BindableService;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.ClientCallStreamObserver;
import io.grpc.stub.ClientResponseObserver;
import io.grpc.stub.StreamObserver;
import java.util.Iterator;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** How a client cancellation reaches the generated blocking handlers, through real grpc. */
class CancellationEndToEndTest {

  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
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
    executor.shutdownNow();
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
        new RouteGuideBlockingGrpc.RouteGuideBlockingImplBase(executor) {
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

  @Test
  void writerOnAnotherThread_isReleasedWhenTheClientCancelsWhileItWaitsForReady()
      throws Exception {
    CountDownLatch writerFinished = new CountDownLatch(1);
    AtomicBoolean lastWriteResult = new AtomicBoolean(true);
    start(
        new RouteGuideBlockingGrpc.RouteGuideBlockingImplBase(executor) {
          @Override
          public void listFeatures(Rectangle request, BlockingResponseWriter<Feature> writer)
              throws InterruptedException {
            Thread forked =
                Thread.ofVirtual()
                    .start(
                        () -> {
                          try {
                            boolean accepted;
                            do {
                              accepted = writer.write(Feature.getDefaultInstance());
                            } while (accepted);
                            lastWriteResult.set(false);
                          } catch (StatusException e) {
                            lastWriteResult.set(false);
                          } finally {
                            writerFinished.countDown();
                          }
                        });
            forked.join();
          }
        });

    // Request exactly one message, then stop: the server's stream stops being ready.
    CountDownLatch gotOne = new CountDownLatch(1);
    AtomicReference<ClientCallStreamObserver<Rectangle>> requestStream = new AtomicReference<>();
    RouteGuideGrpc.newStub(channel)
        .listFeatures(
            Rectangle.getDefaultInstance(),
            new ClientResponseObserver<Rectangle, Feature>() {
              @Override
              public void beforeStart(ClientCallStreamObserver<Rectangle> stream) {
                requestStream.set(stream);
                stream.disableAutoRequestWithInitial(1);
              }

              @Override
              public void onNext(Feature value) {
                gotOne.countDown();
              }

              @Override
              public void onError(Throwable t) {}

              @Override
              public void onCompleted() {}
            });
    assertTrue(gotOne.await(5, TimeUnit.SECONDS));
    assertFalse(
        writerFinished.await(300, TimeUnit.MILLISECONDS),
        "the writer should be parked waiting for the client to read");

    requestStream.get().cancel("client gave up", null);

    assertTrue(
        writerFinished.await(5, TimeUnit.SECONDS),
        "cancellation must release a writer waiting for readiness on any thread");
    assertFalse(lastWriteResult.get());
  }

  @Test
  void executorThatRunsTasksOnTheCallingThread_failsTheCallInsteadOfHanging() throws Exception {
    AtomicBoolean handlerRan = new AtomicBoolean();
    start(
        new RouteGuideBlockingGrpc.RouteGuideBlockingImplBase(Runnable::run) {
          @Override
          public Feature getFeature(Point request) {
            handlerRan.set(true);
            return Feature.getDefaultInstance();
          }
        });

    StatusRuntimeException e =
        assertThrows(
            StatusRuntimeException.class,
            () ->
                RouteGuideGrpc.newBlockingStub(channel)
                    .withDeadlineAfter(5, TimeUnit.SECONDS)
                    .getFeature(Point.getDefaultInstance()));

    assertEquals(Status.Code.UNKNOWN, e.getStatus().getCode());
    assertFalse(handlerRan.get(), "the handler must not run on grpc's thread");
  }

  @Test
  void bidiRead_throwsCancelledWhenTheClientCancelsBeforeHalfClosing() throws Exception {
    CountDownLatch readOne = new CountDownLatch(1);
    AtomicReference<Status.Code> readFailure = new AtomicReference<>();
    CountDownLatch handlerDone = new CountDownLatch(1);
    start(
        new RouteGuideBlockingGrpc.RouteGuideBlockingImplBase(executor) {
          @Override
          public void routeChat(BlockingServerCall<RouteNote, RouteNote> call)
              throws StatusException {
            try {
              while (call.read() != null) {
                readOne.countDown();
              }
            } catch (StatusException e) {
              readFailure.set(e.getStatus().getCode());
              throw e;
            } finally {
              handlerDone.countDown();
            }
          }
        });

    AtomicReference<ClientCallStreamObserver<RouteNote>> requestStream = new AtomicReference<>();
    StreamObserver<RouteNote> requests =
        RouteGuideGrpc.newStub(channel)
            .routeChat(
                new ClientResponseObserver<RouteNote, RouteNote>() {
                  @Override
                  public void beforeStart(ClientCallStreamObserver<RouteNote> stream) {
                    requestStream.set(stream);
                  }

                  @Override
                  public void onNext(RouteNote value) {}

                  @Override
                  public void onError(Throwable t) {}

                  @Override
                  public void onCompleted() {}
                });
    requests.onNext(RouteNote.getDefaultInstance());
    assertTrue(readOne.await(5, TimeUnit.SECONDS), "handler should have read the first note");

    requestStream.get().cancel("client gave up", null);

    assertTrue(handlerDone.await(5, TimeUnit.SECONDS), "a parked read must be woken by the cancel");
    assertEquals(Status.Code.CANCELLED, readFailure.get());
  }

  @Test
  void deadline_releasesAWriterParkedOnBackpressure() throws Exception {
    CountDownLatch writerReleased = new CountDownLatch(1);
    AtomicBoolean lastWriteAccepted = new AtomicBoolean(true);
    start(
        new RouteGuideBlockingGrpc.RouteGuideBlockingImplBase(executor) {
          @Override
          public void listFeatures(Rectangle request, BlockingResponseWriter<Feature> writer) {
            try {
              while (writer.write(Feature.getDefaultInstance())) {
                // keep writing until the call ends
              }
              lastWriteAccepted.set(false);
            } catch (StatusException e) {
              lastWriteAccepted.set(false);
            } finally {
              writerReleased.countDown();
            }
          }
        });

    // Ask for one message and never more, so the writer parks; the deadline must free it.
    RouteGuideGrpc.newStub(channel)
        .withDeadlineAfter(300, TimeUnit.MILLISECONDS)
        .listFeatures(
            Rectangle.getDefaultInstance(),
            new ClientResponseObserver<Rectangle, Feature>() {
              @Override
              public void beforeStart(ClientCallStreamObserver<Rectangle> stream) {
                stream.disableAutoRequestWithInitial(1);
              }

              @Override
              public void onNext(Feature value) {}

              @Override
              public void onError(Throwable t) {}

              @Override
              public void onCompleted() {}
            });

    assertTrue(
        writerReleased.await(5, TimeUnit.SECONDS), "the deadline must release the parked writer");
    assertFalse(lastWriteAccepted.get());
  }
}
