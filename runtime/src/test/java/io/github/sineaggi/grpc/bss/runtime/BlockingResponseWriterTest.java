package io.github.sineaggi.grpc.bss.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.grpc.Status;
import io.grpc.StatusException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class BlockingResponseWriterTest {

  @Test
  void write_returnsTrueAndDelegatesOnHappyPath() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingResponseWriter<String> writer = new BlockingResponseWriter<>(resp);
    assertTrue(writer.write("reply1"));
    assertEquals(List.of("reply1"), resp.values);
  }

  @Test
  void write_returnsFalseWithoutCallingOnNextWhenCancelled() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    resp.cancelled.set(true);
    BlockingResponseWriter<String> writer = new BlockingResponseWriter<>(resp);
    assertFalse(writer.write("reply1"));
    assertTrue(resp.values.isEmpty());
  }

  @Test
  void write_returnsFalseImmediatelyWhenCancelledWhileNotReady() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingResponseWriter<String> writer = new BlockingResponseWriter<>(resp);
    // After a client cancels, grpc never reports the stream ready again, so waiting for
    // readiness here would hang; cancellation has to take precedence over backpressure.
    resp.ready.set(false);
    resp.cancelled.set(true);

    assertFalse(writer.write("dropped"));
    assertTrue(resp.values.isEmpty());
  }

  @Test
  void write_throwsCheckedStatusExceptionWhenOnNextThrows() {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    resp.throwOnNextException = Status.CANCELLED.asRuntimeException();
    BlockingResponseWriter<String> writer = new BlockingResponseWriter<>(resp);

    StatusException e = assertThrows(StatusException.class, () -> writer.write("reply1"));
    assertEquals(Status.Code.CANCELLED, e.getStatus().getCode());
  }

  @Test
  void write_blocksUntilStreamBecomesReadyAgain() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    resp.ready.set(false);
    BlockingResponseWriter<String> writer = new BlockingResponseWriter<>(resp);
    CountDownLatch writeReturned = new CountDownLatch(1);
    AtomicBoolean result = new AtomicBoolean();

    Thread writerThread =
        new Thread(
            () -> {
              try {
                result.set(writer.write("reply1"));
              } catch (StatusException e) {
                throw new RuntimeException(e);
              } finally {
                writeReturned.countDown();
              }
            });
    writerThread.start();

    assertFalse(
        writeReturned.await(200, TimeUnit.MILLISECONDS), "write should block while not ready");
    assertTrue(resp.values.isEmpty(), "onNext must not be called until the stream is ready");

    resp.setReady(true);

    assertTrue(writeReturned.await(2, TimeUnit.SECONDS), "write should return once ready");
    assertTrue(result.get());
    assertEquals(List.of("reply1"), resp.values);
    writerThread.join(2_000);
  }

  @Test
  void write_throwsCancelledWhenInterruptedWhileWaitingForReady() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    resp.ready.set(false);
    BlockingResponseWriter<String> writer = new BlockingResponseWriter<>(resp);
    CountDownLatch writeReturned = new CountDownLatch(1);
    AtomicReference<Throwable> thrown = new AtomicReference<>();

    Thread writerThread =
        new Thread(
            () -> {
              try {
                writer.write("reply1");
              } catch (Throwable t) {
                thrown.set(t);
              } finally {
                writeReturned.countDown();
              }
            });
    writerThread.start();

    assertFalse(
        writeReturned.await(200, TimeUnit.MILLISECONDS), "write should block while not ready");
    writerThread.interrupt();

    assertTrue(
        writeReturned.await(2, TimeUnit.SECONDS), "write should return once interrupted");
    assertInstanceOf(StatusException.class, thrown.get());
    assertEquals(Status.Code.CANCELLED, ((StatusException) thrown.get()).getStatus().getCode());
    writerThread.join(2_000);
  }
}
