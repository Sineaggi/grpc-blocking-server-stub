package io.github.sineaggi.grpc.bss.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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
}
