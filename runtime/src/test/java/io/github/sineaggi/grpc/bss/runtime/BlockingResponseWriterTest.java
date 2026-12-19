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
import java.util.concurrent.atomic.AtomicInteger;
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

    assertTrue(writeReturned.await(2, TimeUnit.SECONDS), "write should return once interrupted");
    assertInstanceOf(StatusException.class, thrown.get());
    assertEquals(Status.Code.CANCELLED, ((StatusException) thrown.get()).getStatus().getCode());
    writerThread.join(2_000);
  }

  @Test
  void write_fromSeveralThreadsAtOnce_neverOverlapsInsideOnNext() throws Exception {
    AtomicInteger inFlight = new AtomicInteger();
    AtomicInteger maxInFlight = new AtomicInteger();
    AtomicInteger delivered = new AtomicInteger();
    FakeServerCallStreamObserver<String> resp =
        new FakeServerCallStreamObserver<String>() {
          @Override
          public void onNext(String value) {
            // grpc's ServerCall allows one call at a time; record any overlap.
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            long end = System.nanoTime() + 20_000;
            while (System.nanoTime() < end) {
              Thread.onSpinWait();
            }
            inFlight.decrementAndGet();
            delivered.incrementAndGet();
          }
        };
    BlockingResponseWriter<String> writer = new BlockingResponseWriter<>(resp);
    int threads = 4;
    int writesPerThread = 200;
    CountDownLatch go = new CountDownLatch(1);
    Thread[] writers = new Thread[threads];
    for (int t = 0; t < threads; t++) {
      writers[t] =
          new Thread(
              () -> {
                try {
                  go.await();
                  for (int i = 0; i < writesPerThread; i++) {
                    writer.write("reply");
                  }
                } catch (Exception e) {
                  throw new RuntimeException(e);
                }
              });
      writers[t].start();
    }

    go.countDown();
    for (Thread w : writers) {
      w.join(10_000);
    }

    assertEquals(threads * writesPerThread, delivered.get());
    assertEquals(1, maxInFlight.get(), "onNext must never run on two threads at once");
  }

  @Test
  void onReadyCallback_isNotHeldUpByAWriteInProgress() throws Exception {
    CountDownLatch inOnNext = new CountDownLatch(1);
    CountDownLatch releaseOnNext = new CountDownLatch(1);
    FakeServerCallStreamObserver<String> resp =
        new FakeServerCallStreamObserver<String>() {
          @Override
          public void onNext(String value) {
            inOnNext.countDown();
            try {
              releaseOnNext.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }
        };
    BlockingResponseWriter<String> writer = new BlockingResponseWriter<>(resp);
    Thread writerThread =
        new Thread(
            () -> {
              try {
                writer.write("reply1");
              } catch (StatusException e) {
                throw new RuntimeException(e);
              }
            });
    writerThread.start();
    assertTrue(inOnNext.await(2, TimeUnit.SECONDS), "writer should be inside onNext");

    // grpc runs the onReady handler on its own thread; it must not wait for a write.
    CountDownLatch readyReturned = new CountDownLatch(1);
    Thread grpcThread =
        new Thread(
            () -> {
              resp.setReady(true);
              readyReturned.countDown();
            });
    grpcThread.start();
    try {
      assertTrue(
          readyReturned.await(1, TimeUnit.SECONDS),
          "the onReady handler must not block behind an in-progress onNext");
    } finally {
      releaseOnNext.countDown();
      writerThread.join(2_000);
      grpcThread.join(2_000);
    }
  }

  @Test
  void write_returnsFalseWhenCancelledWhileWaitingForReady_withoutAnInterrupt() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    resp.ready.set(false);
    BlockingResponseWriter<String> writer = new BlockingResponseWriter<>(resp);
    CountDownLatch writeReturned = new CountDownLatch(1);
    AtomicBoolean result = new AtomicBoolean(true);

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

    resp.cancel();

    assertTrue(
        writeReturned.await(2, TimeUnit.SECONDS),
        "cancellation alone must wake a writer waiting for readiness");
    assertFalse(result.get(), "write reports a canceled call by returning false");
    assertTrue(resp.values.isEmpty());
    writerThread.join(2_000);
  }

  @Test
  void cancellation_isNotHeldUpByAWriteInProgress() throws Exception {
    CountDownLatch inOnNext = new CountDownLatch(1);
    CountDownLatch releaseOnNext = new CountDownLatch(1);
    FakeServerCallStreamObserver<String> resp =
        new FakeServerCallStreamObserver<String>() {
          @Override
          public void onNext(String value) {
            inOnNext.countDown();
            try {
              releaseOnNext.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }
        };
    BlockingResponseWriter<String> writer = new BlockingResponseWriter<>(resp);
    Thread writerThread =
        new Thread(
            () -> {
              try {
                writer.write("reply1");
              } catch (StatusException e) {
                throw new RuntimeException(e);
              }
            });
    writerThread.start();
    assertTrue(inOnNext.await(2, TimeUnit.SECONDS), "writer should be inside onNext");

    // grpc runs cancel (and onReady) handlers on its own thread; they must not wait for a write.
    CountDownLatch cancelReturned = new CountDownLatch(1);
    Thread grpcThread =
        new Thread(
            () -> {
              resp.cancel();
              cancelReturned.countDown();
            });
    grpcThread.start();
    try {
      assertTrue(
          cancelReturned.await(1, TimeUnit.SECONDS),
          "the cancel handler must not block behind an in-progress onNext");
    } finally {
      releaseOnNext.countDown();
      writerThread.join(2_000);
      grpcThread.join(2_000);
    }
  }
}
