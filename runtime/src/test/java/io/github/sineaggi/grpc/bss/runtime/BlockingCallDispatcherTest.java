package io.github.sineaggi.grpc.bss.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.grpc.Context;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class BlockingCallDispatcherTest {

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

  @Test
  void dispatch_runsTaskOnTheExecutor() throws Exception {
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      BlockingCallDispatcher dispatcher = new BlockingCallDispatcher(executor);
      CountDownLatch ran = new CountDownLatch(1);
      AtomicBoolean isVirtual = new AtomicBoolean(false);

      dispatcher.dispatch(
          () -> {
            isVirtual.set(Thread.currentThread().isVirtual());
            ran.countDown();
          });

      assertTrue(ran.await(2, TimeUnit.SECONDS), "task should have run");
      assertTrue(isVirtual.get(), "task should have run on the executor's virtual thread");
    }
  }

  @Test
  void dispatch_propagatesRejectedExecutionExceptionAndNeverRunsTask() {
    Executor alwaysRejects =
        runnable -> {
          throw new RejectedExecutionException("full");
        };
    BlockingCallDispatcher dispatcher = new BlockingCallDispatcher(alwaysRejects);
    AtomicBoolean ran = new AtomicBoolean(false);

    assertThrows(RejectedExecutionException.class, () -> dispatcher.dispatch(() -> ran.set(true)));

    assertFalse(ran.get(), "task must never run when the executor rejects it");
  }

  @Test
  void dispatch_failsAndNeverRunsTaskWhenTheExecutorRunsItOnTheCallingThread() {
    BlockingCallDispatcher dispatcher = new BlockingCallDispatcher(Runnable::run);
    AtomicBoolean ran = new AtomicBoolean(false);

    assertThrows(IllegalStateException.class, () -> dispatcher.dispatch(() -> ran.set(true)));

    assertFalse(
        ran.get(),
        "running the task inline would block grpc's callback thread, so it must not run");
  }

  @Test
  void dispatch_runsTaskThatTheExecutorRunsOnTheCallingThreadAfterDispatchReturned() {
    List<Runnable> queued = new ArrayList<>();
    BlockingCallDispatcher dispatcher = new BlockingCallDispatcher((Executor) queued::add);
    AtomicBoolean ran = new AtomicBoolean(false);

    dispatcher.dispatch(() -> ran.set(true));
    queued.forEach(Runnable::run);

    assertTrue(ran.get(), "a task run later on the same thread no longer blocks the caller");
  }

  @Test
  void dispatch_propagatesCallingThreadsContextToTheDispatchedTask() throws Exception {
    Context.Key<String> key = Context.key("test-key");
    Context context = Context.current().withValue(key, "hello");
    AtomicReference<String> seenValue = new AtomicReference<>();
    CountDownLatch ran = new CountDownLatch(1);
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      BlockingCallDispatcher dispatcher = new BlockingCallDispatcher(executor);
      Context previous = context.attach();
      try {
        dispatcher.dispatch(
            () -> {
              seenValue.set(key.get());
              ran.countDown();
            });
      } finally {
        context.detach(previous);
      }
      assertTrue(ran.await(2, TimeUnit.SECONDS), "task should have run");
    }
    assertEquals(
        "hello",
        seenValue.get(),
        "dispatched task should see the Context that was current on the calling thread");
  }

  @Test
  void dispatch_deliversContextCancellationToTheTaskWithoutInterruptingIt() throws Exception {
    Context.CancellableContext cancellableContext = Context.current().withCancellation();
    CountDownLatch taskStarted = new CountDownLatch(1);
    CountDownLatch cancelReturned = new CountDownLatch(1);
    CountDownLatch sawCancellation = new CountDownLatch(1);
    AtomicBoolean interrupted = new AtomicBoolean();
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      BlockingCallDispatcher dispatcher = new BlockingCallDispatcher(executor);
      Context previous = cancellableContext.attach();
      try {
        dispatcher.dispatch(
            () -> {
              taskStarted.countDown();
              while (!Context.current().isCancelled()) {
                Thread.onSpinWait();
              }
              // cancel() notifies listeners before returning, so once it has returned any
              // interrupt a listener sent has already landed.
              while (cancelReturned.getCount() > 0) {
                Thread.onSpinWait();
              }
              interrupted.set(Thread.currentThread().isInterrupted());
              sawCancellation.countDown();
            });
      } finally {
        cancellableContext.detach(previous);
      }
      assertTrue(taskStarted.await(2, TimeUnit.SECONDS), "task should have started");
      cancellableContext.cancel(null);
      cancelReturned.countDown();
      assertTrue(
          sawCancellation.await(2, TimeUnit.SECONDS),
          "task should observe cancellation through its Context");
    }
    assertFalse(interrupted.get(), "cancellation is cooperative: the thread is never interrupted");
  }

  @Test
  void dispatch_letsAnErrorFromTheTaskReachTheExecutor() throws Exception {
    AtomicReference<Throwable> uncaught = new AtomicReference<>();
    CountDownLatch uncaughtLatch = new CountDownLatch(1);
    Executor executor =
        runnable -> {
          Thread thread = new Thread(runnable);
          thread.setUncaughtExceptionHandler(
              (t, e) -> {
                uncaught.set(e);
                uncaughtLatch.countDown();
              });
          thread.start();
        };
    BlockingCallDispatcher dispatcher = new BlockingCallDispatcher(executor);

    dispatcher.dispatch(
        () -> {
          throw new AssertionError("boom");
        });

    assertTrue(uncaughtLatch.await(2, TimeUnit.SECONDS), "the Error must not be swallowed");
    assertInstanceOf(AssertionError.class, uncaught.get());
  }
}
