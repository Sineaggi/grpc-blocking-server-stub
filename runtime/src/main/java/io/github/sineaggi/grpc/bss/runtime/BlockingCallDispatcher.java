package io.github.sineaggi.grpc.bss.runtime;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;

public final class BlockingCallDispatcher {

  private final ThreadFactory threadFactory;

  public BlockingCallDispatcher(ThreadFactory threadFactory) {
    this.threadFactory = threadFactory;
  }

  public void dispatch(Runnable task) {
    Thread thread = threadFactory.newThread(task);
    if (thread == null) {
      throw new RejectedExecutionException(
          "ThreadFactory declined to create a thread for this call");
    }
    thread.start();
  }
}
