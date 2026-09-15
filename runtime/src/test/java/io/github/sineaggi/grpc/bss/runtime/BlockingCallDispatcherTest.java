package io.github.sineaggi.grpc.bss.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.grpc.Context;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class BlockingCallDispatcherTest {

  @Test
  void dispatch_runsTaskOnAThreadFromTheFactory() throws Exception {
    BlockingCallDispatcher dispatcher = new BlockingCallDispatcher(Thread.ofVirtual().factory());
    CountDownLatch ran = new CountDownLatch(1);
    AtomicBoolean isVirtual = new AtomicBoolean(false);

    dispatcher.dispatch(
        () -> {
          isVirtual.set(Thread.currentThread().isVirtual());
          ran.countDown();
        });

    assertTrue(ran.await(2, TimeUnit.SECONDS), "task should have run");
    assertTrue(isVirtual.get(), "task should have run on a virtual thread from the factory");
  }

  @Test
  void dispatch_throwsRejectedExecutionExceptionAndNeverRunsTaskWhenFactoryReturnsNull() {
    ThreadFactory alwaysDeclines = runnable -> null;
    BlockingCallDispatcher dispatcher = new BlockingCallDispatcher(alwaysDeclines);
    AtomicBoolean ran = new AtomicBoolean(false);

    assertThrows(RejectedExecutionException.class, () -> dispatcher.dispatch(() -> ran.set(true)));

    assertFalse(ran.get(), "task must never run when the factory declines to create a thread");
  }

  @Test
  void dispatch_propagatesCallingThreadsContextToTheDispatchedThread() throws Exception {
    Context.Key<String> key = Context.key("test-key");
    Context context = Context.current().withValue(key, "hello");
    Context previous = context.attach();
    AtomicReference<String> seenValue = new AtomicReference<>();
    CountDownLatch ran = new CountDownLatch(1);
    try {
      BlockingCallDispatcher dispatcher = new BlockingCallDispatcher(Thread.ofVirtual().factory());
      dispatcher.dispatch(
          () -> {
            seenValue.set(key.get());
            ran.countDown();
          });
      assertTrue(ran.await(2, TimeUnit.SECONDS), "task should have run");
    } finally {
      context.detach(previous);
    }
    assertEquals(
        "hello",
        seenValue.get(),
        "dispatched task should see the Context that was current on the calling thread");
  }

  @Test
  void dispatch_interruptsTaskThreadWhenTheCapturedContextIsCancelled() throws Exception {
    Context.CancellableContext cancellableContext = Context.current().withCancellation();
    Context previous = cancellableContext.attach();
    CountDownLatch taskStarted = new CountDownLatch(1);
    CountDownLatch taskInterrupted = new CountDownLatch(1);
    try {
      BlockingCallDispatcher dispatcher = new BlockingCallDispatcher(Thread.ofVirtual().factory());
      dispatcher.dispatch(
          () -> {
            taskStarted.countDown();
            try {
              Thread.sleep(30_000);
            } catch (InterruptedException e) {
              taskInterrupted.countDown();
            }
          });
      assertTrue(taskStarted.await(2, TimeUnit.SECONDS), "task should have started");
      cancellableContext.cancel(null);
      assertTrue(
          taskInterrupted.await(2, TimeUnit.SECONDS),
          "task thread should have been interrupted once its Context was cancelled");
    } finally {
      cancellableContext.detach(previous);
    }
  }

  @Test
  void dispatch_removesCancellationListenerAfterTaskCompletesNormally() throws Exception {
    Context.CancellableContext cancellableContext = Context.current().withCancellation();
    Context previous = cancellableContext.attach();
    CountDownLatch ran = new CountDownLatch(1);
    try {
      BlockingCallDispatcher dispatcher = new BlockingCallDispatcher(Thread.ofVirtual().factory());
      dispatcher.dispatch(ran::countDown);
      assertTrue(ran.await(2, TimeUnit.SECONDS), "task should have run");
      // Cancelling after the task has already finished must not throw or otherwise misbehave --
      // the listener registered for that task should have been removed once it completed.
      cancellableContext.cancel(null);
    } finally {
      cancellableContext.detach(previous);
    }
  }

  @Test
  void defaultThreadFactory_createsVirtualThreadsOnAJdkThatHasThem() {
    // The runtime is compiled for Java 8, so it finds Thread.ofVirtual() reflectively; this
    // pins that the lookup actually works on the JDK the tests run on.
    Thread thread = BlockingCallDispatcher.defaultThreadFactory().newThread(() -> {});
    assertTrue(thread.isVirtual(), "default factory should produce virtual threads on JDK 21+");
  }

  @Test
  void noArgConstructor_dispatchesOnAVirtualThread() throws Exception {
    BlockingCallDispatcher dispatcher = new BlockingCallDispatcher();
    CountDownLatch ran = new CountDownLatch(1);
    AtomicBoolean isVirtual = new AtomicBoolean(false);

    dispatcher.dispatch(
        () -> {
          isVirtual.set(Thread.currentThread().isVirtual());
          ran.countDown();
        });

    assertTrue(ran.await(2, TimeUnit.SECONDS), "task should have run");
    assertTrue(isVirtual.get(), "no-arg dispatcher should default to virtual threads");
  }

  @Test
  void resolveDefaultThreadFactory_fallsBackToPlatformThreadsWhenTheJdkHasNoVirtualThreads() {
    // Simulates a JDK before 21 by pointing the reflective lookup at a class that does not exist,
    // which is the same failure Class.forName produces there.
    ThreadFactory fallback =
        BlockingCallDispatcher.resolveDefaultThreadFactory("java.lang.Thread$NoSuchBuilder");
    Thread thread = fallback.newThread(() -> {});
    assertFalse(thread.isVirtual(), "fallback must produce platform threads");
  }
}
