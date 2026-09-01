package grpcvt.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.grpc.Status;
import io.grpc.StatusException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class BlockingServerCallTest {

  @Test
  void read_returnsValueAfterOnNext() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = new BlockingServerCall<>(resp);
    call.onNext("hello");
    assertEquals("hello", call.read());
  }

  @Test
  void read_returnsNullAfterOnCompletedWithNothingPending() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = new BlockingServerCall<>(resp);
    call.onCompleted();
    assertNull(call.read());
    assertNull(call.read()); // sticky
  }

  @Test
  void read_throwsStatusExceptionAfterOnError() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = new BlockingServerCall<>(resp);
    call.onError(Status.INTERNAL.withDescription("boom").asRuntimeException());

    StatusException first = assertThrows(StatusException.class, call::read);
    assertEquals(Status.Code.INTERNAL, first.getStatus().getCode());
    assertThrows(StatusException.class, call::read); // sticky
  }

  @Test
  void hasNext_trueThenReadReturnsSameValueWithoutDoubleConsuming() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = new BlockingServerCall<>(resp);
    call.onNext("a");
    assertTrue(call.hasNext());
    assertEquals("a", call.read());
  }

  @Test
  void hasNext_falseAfterCompleted() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = new BlockingServerCall<>(resp);
    call.onCompleted();
    assertFalse(call.hasNext());
  }

  @Test
  void write_returnsTrueAndDelegatesOnHappyPath() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = new BlockingServerCall<>(resp);
    assertTrue(call.write("reply1"));
    assertEquals(List.of("reply1"), resp.values);
  }

  @Test
  void write_returnsFalseWithoutCallingOnNextWhenCancelled() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    resp.cancelled = true;
    BlockingServerCall<String, String> call = new BlockingServerCall<>(resp);
    assertFalse(call.write("reply1"));
    assertTrue(resp.values.isEmpty());
  }

  @Test
  void write_throwsCheckedStatusExceptionWhenOnNextThrows() {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    resp.throwOnNextException = Status.CANCELLED.asRuntimeException();
    BlockingServerCall<String, String> call = new BlockingServerCall<>(resp);

    StatusException e = assertThrows(StatusException.class, () -> call.write("reply1"));
    assertEquals(Status.Code.CANCELLED, e.getStatus().getCode());
  }

  @Test
  void backpressure_secondOnNextBlocksUntilFirstIsRead() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = new BlockingServerCall<>(resp);
    call.onNext("first");

    CountDownLatch secondOnNextStarted = new CountDownLatch(1);
    AtomicBoolean secondOnNextReturned = new AtomicBoolean(false);
    Thread producer = new Thread(() -> {
      secondOnNextStarted.countDown();
      call.onNext("second");
      secondOnNextReturned.set(true);
    });
    producer.start();
    secondOnNextStarted.await();
    Thread.sleep(200);
    assertFalse(secondOnNextReturned.get(), "second onNext should still be blocked");

    assertEquals("first", call.read());
    producer.join(2000);
    assertTrue(secondOnNextReturned.get(), "second onNext should have returned after read()");
    assertEquals("second", call.read());
  }

  @Test
  void crossThread_readerBlocksUntilAnotherThreadDelivers() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = new BlockingServerCall<>(resp);
    AtomicReference<String> readValue = new AtomicReference<>();
    Thread reader = new Thread(() -> {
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
    new BlockingServerCall<String, String>(resp);
    assertEquals(1, resp.disableAutoRequestCallCount);
    assertEquals(List.of(1), resp.requestCalls);
  }

  @Test
  void read_requestsOneMoreMessageAfterEachSuccessfulConsumption() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = new BlockingServerCall<>(resp);
    resp.requestCalls.clear(); // isolate read()'s own request(1) calls from the constructor's primer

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
    BlockingServerCall<String, String> call = new BlockingServerCall<>(resp);
    resp.requestCalls.clear();

    call.onCompleted();
    assertNull(call.read()); // terminal, sticky
    assertTrue(resp.requestCalls.isEmpty());
  }

  @Test
  void read_doesNotRequestAfterTerminalError() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = new BlockingServerCall<>(resp);
    resp.requestCalls.clear();

    call.onError(Status.INTERNAL.asRuntimeException());
    assertThrows(StatusException.class, call::read);
    assertTrue(resp.requestCalls.isEmpty());
  }

  @Test
  void hasNext_neverRequestsRegardlessOfCallCount() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingServerCall<String, String> call = new BlockingServerCall<>(resp);
    resp.requestCalls.clear();

    call.onNext("a");
    call.hasNext();
    call.hasNext();
    call.hasNext();
    assertTrue(resp.requestCalls.isEmpty());
  }
}
