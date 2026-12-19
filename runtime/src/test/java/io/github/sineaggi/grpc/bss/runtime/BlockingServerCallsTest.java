package io.github.sineaggi.grpc.bss.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class BlockingServerCallsTest {

  private static final ThreadFactory VIRTUAL = Thread.ofVirtual().factory();
  private static final Executor REJECTING =
      runnable -> {
        throw new RejectedExecutionException("full");
      };

  private static final MethodDescriptor.Marshaller<String> STRING_MARSHALLER =
      new MethodDescriptor.Marshaller<String>() {
        @Override
        public InputStream stream(String value) {
          return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public String parse(InputStream stream) {
          try {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
          } catch (Exception e) {
            throw new RuntimeException(e);
          }
        }
      };

  private static final MethodDescriptor<String, String> METHOD =
      MethodDescriptor.<String, String>newBuilder()
          .setType(MethodDescriptor.MethodType.UNARY)
          .setFullMethodName("routeguide.RouteGuide/GetFeature")
          .setRequestMarshaller(STRING_MARSHALLER)
          .setResponseMarshaller(STRING_MARSHALLER)
          .build();

  /** Every bridge dispatches asynchronously, so tests need to wait for the terminal event. */
  private static final class TerminatingObserver<V> extends FakeServerCallStreamObserver<V> {
    private final CountDownLatch terminated = new CountDownLatch(1);

    @Override
    public void onError(Throwable t) {
      super.onError(t);
      terminated.countDown();
    }

    @Override
    public void onCompleted() {
      super.onCompleted();
      terminated.countDown();
    }

    void awaitTerminal() throws InterruptedException {
      assertTrue(terminated.await(2, TimeUnit.SECONDS), "RPC should have completed or errored");
    }

    Status errorStatus() {
      assertNotNull(error, "expected the RPC to fail, but it completed without an error");
      return Status.fromThrowable(error);
    }
  }

  /**
   * Wraps each dispatched Runnable so a test can see what the catch chain leaves behind on the
   * thread: an escaped Throwable, or the interrupt flag.
   */
  private static final class ProbingThreadFactory implements ThreadFactory {
    final AtomicReference<Throwable> escaped = new AtomicReference<>();
    final AtomicBoolean interruptedAfterRun = new AtomicBoolean();
    final CountDownLatch finished = new CountDownLatch(1);

    @Override
    public Thread newThread(Runnable r) {
      return VIRTUAL.newThread(
          () -> {
            try {
              r.run();
            } catch (Throwable t) {
              escaped.set(t);
            } finally {
              interruptedAfterRun.set(Thread.currentThread().isInterrupted());
              finished.countDown();
            }
          });
    }

    void awaitFinished() throws InterruptedException {
      assertTrue(finished.await(2, TimeUnit.SECONDS), "dispatched thread should have finished");
    }
  }

  private static BlockingCallDispatcher dispatcher(ThreadFactory factory) {
    return new BlockingCallDispatcher(Executors.newThreadPerTaskExecutor(factory));
  }

  private static BlockingCallDispatcher dispatcher(Executor executor) {
    return new BlockingCallDispatcher(executor);
  }

  // ---- unary: happy path and every row of the shared catch chain ----

  @Test
  void unaryCall_sendsReturnValueThenCompletes() throws Exception {
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    BlockingServerCalls.unaryCall(dispatcher(VIRTUAL), "req", resp, request -> request + "!");
    resp.awaitTerminal();
    assertEquals(List.of("req!"), resp.values);
    assertTrue(resp.completed);
    assertNull(resp.error);
  }

  @Test
  void unaryCall_statusException_passesThroughUnchanged() throws Exception {
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    Metadata trailers = new Metadata();
    StatusException thrown = Status.NOT_FOUND.withDescription("nope").asException(trailers);
    BlockingServerCalls.unaryCall(
        dispatcher(VIRTUAL),
        "req",
        resp,
        request -> {
          throw thrown;
        });
    resp.awaitTerminal();
    assertSame(thrown, resp.error, "status exceptions must reach onError untouched");
    assertTrue(resp.values.isEmpty());
  }

  @Test
  void unaryCall_statusRuntimeException_passesThroughUnchanged() throws Exception {
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    StatusRuntimeException thrown = Status.PERMISSION_DENIED.asRuntimeException();
    BlockingServerCalls.unaryCall(
        dispatcher(VIRTUAL),
        "req",
        resp,
        request -> {
          throw thrown;
        });
    resp.awaitTerminal();
    assertSame(thrown, resp.error);
  }

  @Test
  void unaryCall_cancellationException_mapsToCancelled() throws Exception {
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    CancellationException cause = new CancellationException("scope closed");
    BlockingServerCalls.unaryCall(
        dispatcher(VIRTUAL),
        "req",
        resp,
        request -> {
          throw cause;
        });
    resp.awaitTerminal();
    assertEquals(Status.Code.CANCELLED, resp.errorStatus().getCode());
    assertSame(cause, resp.errorStatus().getCause());
  }

  @Test
  void unaryCall_interruptedException_mapsToCancelledAndReassertsTheInterrupt() throws Exception {
    ProbingThreadFactory probe = new ProbingThreadFactory();
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    BlockingServerCalls.unaryCall(
        dispatcher(probe),
        "req",
        resp,
        request -> {
          throw new InterruptedException();
        });
    resp.awaitTerminal();
    probe.awaitFinished();
    assertEquals(Status.Code.CANCELLED, resp.errorStatus().getCode());
    assertTrue(probe.interruptedAfterRun.get(), "the interrupt flag must be re-set after catching");
    assertNull(probe.escaped.get());
  }

  @Test
  void unaryCall_runtimeException_mapsToUnknownWithCause() throws Exception {
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    IllegalStateException cause = new IllegalStateException("bug");
    BlockingServerCalls.unaryCall(
        dispatcher(VIRTUAL),
        "req",
        resp,
        request -> {
          throw cause;
        });
    resp.awaitTerminal();
    assertEquals(Status.Code.UNKNOWN, resp.errorStatus().getCode());
    assertSame(cause, resp.errorStatus().getCause());
  }

  @Test
  void unaryCall_error_reportsUnknownThenRethrows() throws Exception {
    ProbingThreadFactory probe = new ProbingThreadFactory();
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    AssertionError error = new AssertionError("boom");
    BlockingServerCalls.unaryCall(
        dispatcher(probe),
        "req",
        resp,
        request -> {
          throw error;
        });
    resp.awaitTerminal();
    probe.awaitFinished();
    assertEquals(Status.Code.UNKNOWN, resp.errorStatus().getCode());
    assertSame(error, probe.escaped.get(), "an Error must still escape the dispatched thread");
  }

  @Test
  void unaryCall_error_whenOnErrorThrows_stillRethrowsTheOriginalError() throws Exception {
    // grpc's ServerCallStreamObserver.onError throws IllegalStateException on an already closed
    // call; that must not replace the Error the catch chain deliberately rethrows.
    ProbingThreadFactory probe = new ProbingThreadFactory();
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    resp.throwOnErrorException = new IllegalStateException("call already closed");
    AssertionError error = new AssertionError("boom");
    BlockingServerCalls.unaryCall(
        dispatcher(probe),
        "req",
        resp,
        request -> {
          throw error;
        });
    probe.awaitFinished();
    assertSame(error, probe.escaped.get(), "the Error must survive a failing report");
  }

  @Test
  void unaryCall_runtimeException_whenOnErrorThrows_nothingEscapes() throws Exception {
    ProbingThreadFactory probe = new ProbingThreadFactory();
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    resp.throwOnErrorException = new IllegalStateException("call already closed");
    BlockingServerCalls.unaryCall(
        dispatcher(probe),
        "req",
        resp,
        request -> {
          throw new IllegalStateException("bug");
        });
    probe.awaitFinished();
    assertNull(probe.escaped.get(), "a closed call has nothing left to report to");
  }

  @Test
  void unaryCall_rejectedDispatch_reportsUnavailableWithoutRunningTheBody() {
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    AtomicBoolean ran = new AtomicBoolean();
    BlockingServerCalls.unaryCall(
        dispatcher(REJECTING),
        "req",
        resp,
        request -> {
          ran.set(true);
          return request;
        });
    // A declined dispatch is reported synchronously; no waiting needed.
    assertEquals(Status.Code.UNAVAILABLE, resp.errorStatus().getCode());
    assertFalse(ran.get());
  }

  // ---- server streaming ----

  @Test
  void serverStreamingCall_writesEachValueThenCompletes() throws Exception {
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    BlockingServerCalls.serverStreamingCall(
        dispatcher(VIRTUAL),
        "ab",
        resp,
        (request, call) -> {
          for (int i = 0; i < request.length(); i++) {
            call.write(String.valueOf(request.charAt(i)));
          }
        });
    resp.awaitTerminal();
    assertEquals(List.of("a", "b"), resp.values);
    assertTrue(resp.completed);
  }

  @Test
  void serverStreamingCall_buildsTheHandleBeforeDispatching() {
    // setOnReadyHandler is only legal before the service method returns, so the handle (whose
    // writer registers it) must exist even when dispatch is refused.
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    BlockingServerCalls.serverStreamingCall(
        dispatcher(REJECTING), "req", resp, (request, call) -> {});
    assertTrue(resp.hasOnReadyHandler());
    assertEquals(Status.Code.UNAVAILABLE, resp.errorStatus().getCode());
  }

  @Test
  void serverStreamingCall_statusException_passesThroughUnchanged() throws Exception {
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    StatusException thrown = Status.FAILED_PRECONDITION.asException();
    BlockingServerCalls.serverStreamingCall(
        dispatcher(VIRTUAL),
        "req",
        resp,
        (request, call) -> {
          throw thrown;
        });
    resp.awaitTerminal();
    assertSame(thrown, resp.error);
  }

  // ---- client streaming ----

  @Test
  void clientStreamingCall_returnsAnInboundHandleAndSendsTheReturnValue() throws Exception {
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    StreamObserver<String> inbound =
        BlockingServerCalls.clientStreamingCall(
            dispatcher(VIRTUAL),
            resp,
            call -> {
              StringBuilder joined = new StringBuilder();
              String next;
              while ((next = call.read()) != null) {
                joined.append(next);
              }
              return joined.toString();
            });
    assertEquals(1, resp.disableAutoRequestCallCount, "handle must own inbound flow control");
    assertEquals(List.of(1), resp.requestCalls);
    // The fake never paces delivery, and the handle allows exactly one unread message, so feed one
    // message and then the terminal event (which may legally arrive while a message is unread).
    inbound.onNext("only");
    inbound.onCompleted();
    resp.awaitTerminal();
    assertEquals(List.of("only"), resp.values);
    assertTrue(resp.completed);
  }

  @Test
  void clientStreamingCall_rejectedDispatch_reportsUnavailable() {
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    StreamObserver<String> inbound =
        BlockingServerCalls.clientStreamingCall(dispatcher(REJECTING), resp, call -> "never");
    assertNotNull(inbound, "the inbound observer is returned even when dispatch is refused");
    assertEquals(Status.Code.UNAVAILABLE, resp.errorStatus().getCode());
  }

  // ---- bidi ----

  @Test
  void bidiStreamingCall_echoesThenCompletes() throws Exception {
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    StreamObserver<String> inbound =
        BlockingServerCalls.bidiStreamingCall(
            dispatcher(VIRTUAL),
            resp,
            call -> {
              String next;
              while ((next = call.read()) != null) {
                call.write(next + next);
              }
            });
    inbound.onNext("x");
    inbound.onCompleted();
    resp.awaitTerminal();
    assertEquals(List.of("xx"), resp.values);
    assertTrue(resp.completed);
  }

  @Test
  void bidiStreamingCall_rejectedDispatch_reportsUnavailable() {
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    StreamObserver<String> inbound =
        BlockingServerCalls.bidiStreamingCall(dispatcher(REJECTING), resp, call -> {});
    assertNotNull(inbound, "the inbound observer is returned even when dispatch is refused");
    assertEquals(Status.Code.UNAVAILABLE, resp.errorStatus().getCode());
  }

  // ---- unimplemented ----

  @Test
  void unimplementedCall_matchesUpstreamsStatusAndDescription() {
    StatusException e = BlockingServerCalls.unimplementedCall(METHOD);
    assertEquals(Status.Code.UNIMPLEMENTED, e.getStatus().getCode());
    assertEquals(
        "Method routeguide.RouteGuide/GetFeature is unimplemented", e.getStatus().getDescription());
  }

  @Test
  void unaryCall_runtimeExceptionWrappingAStatusException_unwrapsToThatStatus() throws Exception {
    // This is what Status.fromThrowable buys over a hardcoded UNKNOWN/INTERNAL: it walks the
    // cause chain, so a status thrown a few frames down and wrapped by a library still reaches
    // the client intact.
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    StatusException nested = Status.NOT_FOUND.withDescription("deep").asException();
    BlockingServerCalls.unaryCall(
        dispatcher(VIRTUAL),
        "req",
        resp,
        request -> {
          throw new RuntimeException("wrapped", nested);
        });
    resp.awaitTerminal();
    assertEquals(Status.Code.NOT_FOUND, resp.errorStatus().getCode());
    assertEquals("deep", resp.errorStatus().getDescription());
  }

  @Test
  void unaryCall_nullReturn_reportsInternalInsteadOfAMarshallerFailure() throws Exception {
    // A null response would otherwise die inside protobuf's marshaller as an opaque INTERNAL
    // with no hint of where it came from; the bridge names the contract violation instead.
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    BlockingServerCalls.unaryCall(dispatcher(VIRTUAL), "req", resp, request -> null);
    resp.awaitTerminal();
    assertEquals(Status.Code.INTERNAL, resp.errorStatus().getCode());
    assertTrue(
        resp.errorStatus().getDescription().contains("returned null"),
        resp.errorStatus().toString());
    assertTrue(resp.values.isEmpty());
  }

  @Test
  void clientStreamingCall_nullReturn_reportsInternal() throws Exception {
    TerminatingObserver<String> resp = new TerminatingObserver<>();
    StreamObserver<String> inbound =
        BlockingServerCalls.clientStreamingCall(dispatcher(VIRTUAL), resp, call -> null);
    inbound.onCompleted();
    resp.awaitTerminal();
    assertEquals(Status.Code.INTERNAL, resp.errorStatus().getCode());
    assertTrue(
        resp.errorStatus().getDescription().contains("returned null"),
        resp.errorStatus().toString());
    assertTrue(resp.values.isEmpty());
  }
}
