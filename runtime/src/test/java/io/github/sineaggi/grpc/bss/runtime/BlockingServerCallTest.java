package io.github.sineaggi.grpc.bss.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.stub.StreamObserver;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class BlockingServerCallTest {

  @Test
  void read_returnsValueAfterOnNext() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    call.onNext("hello");
    assertEquals("hello", call.read());
  }

  @Test
  void inbound_feedsTheHandleWithoutExposingTheObserverOnIt() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    call.inbound().onNext("x");
    assertEquals("x", call.read());
  }

  @Test
  void forInboundStream_rejectsAnObserverThatIsNotGrpcs() {
    // The handle takes over readiness and inbound flow control, which only grpc's own
    // ServerCallStreamObserver offers; a plain StreamObserver must fail loudly, not be cast.
    StreamObserver<String> plain =
        new StreamObserver<String>() {
          @Override
          public void onNext(String value) {}

          @Override
          public void onError(Throwable t) {}

          @Override
          public void onCompleted() {}
        };
    assertThrows(IllegalArgumentException.class, () -> BlockingServerCall.forInboundStream(plain));
  }

  @Test
  void read_returnsNullAfterOnCompletedWithNothingPending() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    call.onCompleted();
    assertNull(call.read());
    assertNull(call.read()); // sticky
  }

  @Test
  void read_throwsStatusExceptionAfterOnError() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    call.onError(Status.INTERNAL.withDescription("boom").asRuntimeException());

    StatusException first = assertThrows(StatusException.class, call::read);
    assertEquals(Status.Code.INTERNAL, first.getStatus().getCode());
    assertThrows(StatusException.class, call::read); // sticky
  }

  @Test
  void hasNext_trueThenReadReturnsSameValueWithoutDoubleConsuming() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    call.onNext("a");
    assertTrue(call.hasNext());
    assertEquals("a", call.read());
  }

  @Test
  void hasNext_falseAfterCompleted() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    call.onCompleted();
    assertFalse(call.hasNext());
  }

  @Test
  void write_delegatesToUnderlyingBlockingResponseWriter() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    assertTrue(call.write("reply1"));
    assertEquals(List.of("reply1"), resp.values);
  }

  @Test
  void onCompletedRightBehindUnreadOnNext_doesNotBlockPublisher() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    call.onNext("first");

    // grpc delivers half-close (or cancellation) without waiting for another request(1), so it
    // can land while the handler is still busy with "first". That must never park grpc's thread.
    CountDownLatch onCompletedReturned = new CountDownLatch(1);
    Thread producer =
        new Thread(
            () -> {
              call.onCompleted();
              onCompletedReturned.countDown();
            });
    producer.start();
    assertTrue(
        onCompletedReturned.await(2, TimeUnit.SECONDS),
        "onCompleted should return without waiting for the handler to read()");

    assertEquals("first", call.read());
    assertNull(call.read());
    producer.join(2000);
  }

  @Test
  void onNext_whilePreviousMessageUnread_failsImmediately() {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);

    // request(1) permits exactly one delivery until read() consumes it, so a second unread
    // message can only mean the accounting is broken. It must fail right there, not be absorbed.
    call.onNext("first");
    assertThrows(IllegalStateException.class, () -> call.onNext("second"));
  }

  @Test
  void secondTerminal_failsImmediately() {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);

    call.onCompleted();
    assertThrows(IllegalStateException.class, call::onCompleted);
  }

  @Test
  void concurrentReaders_eachMessageIsConsumedExactlyOnce() throws Exception {
    int total = 20_000;
    // A fake whose request(1) delivers the next message synchronously, on the reader's own
    // thread (which real grpc also does under an in-process transport with directExecutor);
    // onCompleted follows the last one.
    AtomicReference<BlockingServerCall<Integer, Integer>> callRef = new AtomicReference<>();
    AtomicInteger delivered = new AtomicInteger();
    FakeServerCallStreamObserver<Integer> feeding =
        new FakeServerCallStreamObserver<Integer>() {
          @Override
          public void request(int count) {
            BlockingServerCall<Integer, Integer> c = callRef.get();
            if (c == null) {
              return; // the constructor's priming request(1); message 0 is delivered below
            }
            int n = delivered.getAndIncrement();
            if (n < total) {
              c.onNext(n);
            } else if (n == total) {
              c.onCompleted();
            }
          }
        };
    BlockingServerCall<Integer, Integer> call = BlockingServerCall.forInboundStream(feeding);
    callRef.set(call);
    // The constructor's request(1) ran before callRef was set; deliver that first message now.
    call.onNext(delivered.getAndIncrement());

    List<Integer> seenA = new ArrayList<>();
    List<Integer> seenB = new ArrayList<>();
    Thread a = new Thread(() -> drain(call, seenA));
    Thread b = new Thread(() -> drain(call, seenB));
    a.start();
    b.start();
    a.join(10_000);
    b.join(10_000);
    assertFalse(a.isAlive() || b.isAlive(), "readers should finish once the stream completes");

    List<Integer> all = new ArrayList<>(seenA);
    all.addAll(seenB);
    assertEquals(total, all.size(), "every message consumed exactly once across both readers");
    assertEquals(total, all.stream().distinct().count(), "no message consumed twice");
  }

  private static void drain(BlockingServerCall<Integer, Integer> call, List<Integer> into) {
    try {
      Integer v;
      while ((v = call.read()) != null) {
        into.add(v);
      }
    } catch (StatusException e) {
      throw new RuntimeException(e);
    }
  }

  @Test
  void overDelivery_alsoFailsTheReaderWithInternal_insteadOfHanging() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    call.onNext("first");
    assertThrows(IllegalStateException.class, () -> call.onNext("second"));

    // grpc closes the call when the callback throws, but nothing else will ever complete this
    // observer, so the violation itself has to terminate the stream for the reader too --
    // otherwise a reader not wired through BlockingCallDispatcher blocks forever.
    assertEquals("first", call.read());
    StatusException e =
        assertTimeoutPreemptively(
            Duration.ofSeconds(2), () -> assertThrows(StatusException.class, call::read));
    assertEquals(Status.Code.INTERNAL, e.getStatus().getCode());
  }

  @Test
  void read_interrupted_throwsCancelledAndKeepsInterruptFlag() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    AtomicReference<StatusException> thrown = new AtomicReference<>();
    AtomicBoolean interruptFlagSet = new AtomicBoolean();
    Thread reader =
        new Thread(
            () -> {
              try {
                call.read();
              } catch (StatusException e) {
                thrown.set(e);
                interruptFlagSet.set(Thread.currentThread().isInterrupted());
              }
            });
    reader.start();
    Thread.sleep(200);
    assertTrue(reader.isAlive(), "reader should be blocked");

    reader.interrupt();
    reader.join(2000);

    assertEquals(Status.Code.CANCELLED, thrown.get().getStatus().getCode());
    assertTrue(interruptFlagSet.get(), "interrupt flag must be re-set for the caller");
  }

  @Test
  void errorBehindUnreadMessage_deliversMessageFirstThenStatus() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    call.onNext("first");
    call.onError(Status.ABORTED.withDescription("late").asRuntimeException());

    assertTrue(call.hasNext());
    assertEquals("first", call.read());
    StatusException e = assertThrows(StatusException.class, call::read);
    assertEquals(Status.Code.ABORTED, e.getStatus().getCode());
    assertThrows(StatusException.class, call::hasNext);
  }

  @Test
  void completionBehindUnreadMessage_deliversMessageFirstThenEnd() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    call.onNext("first");
    call.onCompleted();

    assertTrue(call.hasNext());
    assertEquals("first", call.read());
    assertFalse(call.hasNext());
    assertNull(call.read());
  }

  @Test
  void onNext_afterTerminal_failsImmediately() {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);

    call.onCompleted();
    assertThrows(IllegalStateException.class, () -> call.onNext("late"));
  }

  @Test
  void read_doesNotRequestOnceStreamHasEnded_evenWhenConsumingLastMessage() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    resp.requestCalls.clear();

    call.onNext("last");
    call.onCompleted();
    assertEquals("last", call.read());

    assertTrue(resp.requestCalls.isEmpty(), "nothing more can arrive; requesting is noise");
  }

  @Test
  void crossThread_readerBlocksUntilAnotherThreadDelivers() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    AtomicReference<String> readValue = new AtomicReference<>();
    Thread reader =
        new Thread(
            () -> {
              try {
                readValue.set(call.read());
              } catch (StatusException e) {
                throw new RuntimeException(e);
              }
            });
    reader.start();
    Thread.sleep(200);
    assertTrue(reader.isAlive(), "reader should still be blocked waiting for a value");

    call.onNext("late");
    reader.join(2000);
    assertEquals("late", readValue.get());
  }

  @Test
  void constructor_disablesAutoRequestAndPrimesOneRequest() {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall.<String, String>forInboundStream(resp);
    assertEquals(1, resp.disableAutoRequestCallCount);
    assertEquals(List.of(1), resp.requestCalls);
  }

  @Test
  void read_requestsOneMoreMessageAfterEachSuccessfulConsumption() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    resp.requestCalls
        .clear(); // isolate read()'s own request(1) calls from the constructor's primer

    call.onNext("a");
    call.read();
    assertEquals(List.of(1), resp.requestCalls);

    call.onNext("b");
    call.read();
    assertEquals(List.of(1, 1), resp.requestCalls);
  }

  @Test
  void read_doesNotRequestAfterTerminalCompletion() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    resp.requestCalls.clear();

    call.onCompleted();
    assertNull(call.read()); // terminal, sticky
    assertTrue(resp.requestCalls.isEmpty());
  }

  @Test
  void read_doesNotRequestAfterTerminalError() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    resp.requestCalls.clear();

    call.onError(Status.INTERNAL.asRuntimeException());
    assertThrows(StatusException.class, call::read);
    assertTrue(resp.requestCalls.isEmpty());
  }

  @Test
  void hasNext_neverRequestsRegardlessOfCallCount() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    resp.requestCalls.clear();

    call.onNext("a");
    call.hasNext();
    call.hasNext();
    call.hasNext();
    assertTrue(resp.requestCalls.isEmpty());
  }

  @Test
  void forInboundStream_disablesAutoRequestAndRequestsOneMessage() {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall.forInboundStream(resp);
    assertEquals(1, resp.disableAutoRequestCallCount);
    assertEquals(List.of(1), resp.requestCalls);
  }

  @Test
  void forOutboundOnly_leavesInboundFlowControlAlone() {
    // grpc delivers a server-streaming call's single request as a method parameter, so there is
    // no inbound stream to pace; touching request() here would ask for a message that never comes.
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall.forOutboundOnly(resp);
    assertEquals(0, resp.disableAutoRequestCallCount);
    assertTrue(resp.requestCalls.isEmpty());
  }

  @Test
  void forOutboundOnly_readsAsAnAlreadyEndedStream() {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<?, String> call = BlockingServerCall.forOutboundOnly(resp);
    assertTimeoutPreemptively(
        Duration.ofSeconds(2),
        () -> {
          assertFalse(call.hasNext());
          assertNull(call.read());
        });
  }

  @Test
  void forOutboundOnly_writesThroughToTheResponseObserver() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<?, String> call = BlockingServerCall.forOutboundOnly(resp);
    assertTrue(call.write("reply"));
    assertEquals(List.of("reply"), resp.values);
  }

  @Test
  void inbound_onError_isDeliveredToTheReader() {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = BlockingServerCall.forInboundStream(resp);
    call.inbound().onError(Status.DATA_LOSS.withDescription("via adapter").asRuntimeException());

    StatusException e = assertThrows(StatusException.class, call::read);
    assertEquals(Status.Code.DATA_LOSS, e.getStatus().getCode());
  }
}
