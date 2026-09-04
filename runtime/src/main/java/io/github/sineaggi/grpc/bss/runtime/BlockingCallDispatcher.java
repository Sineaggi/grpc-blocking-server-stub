package io.github.sineaggi.grpc.bss.runtime;

import io.grpc.Context;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class BlockingCallDispatcher {

  private final ThreadFactory threadFactory;

  public BlockingCallDispatcher(ThreadFactory threadFactory) {
    this.threadFactory = threadFactory;
  }

  /**
   * Runs {@code task} on a new thread from the injected {@link ThreadFactory}, propagating the
   * calling thread's {@link Context} (so downstream calls made by {@code task} see the same
   * ambient Context grpc attached for this RPC) and bridging Context cancellation to a real
   * {@link Thread#interrupt()} on that thread. This is the backstop for blocking work that
   * doesn't hit a cooperative cancellation checkpoint on its own (e.g. {@link
   * BlockingServerCall#hasNext()}/{@link BlockingServerCall#read()} or {@link
   * BlockingResponseWriter#write}, which already check for cancellation without needing an
   * interrupt) -- an interruptible blocking call (I/O, {@code Thread.sleep}, etc.) can now
   * actually be preempted when the RPC is canceled, instead of running to completion for
   * nothing.
   */
  public void dispatch(Runnable task) {
    // Context is thread-local, so it must be captured here, on the calling thread, before
    // spawning -- capturing it inside the new thread's task would just see Context.ROOT.
    Context context = Context.current();
    AtomicReference<Thread> threadHolder = new AtomicReference<>();
    Thread thread =
        threadFactory.newThread(
            () -> {
              Context.CancellationListener interruptOnCancel =
                  ctx -> threadHolder.get().interrupt();
              context.addListener(interruptOnCancel, Runnable::run);
              try {
                context.run(task);
              } finally {
                context.removeListener(interruptOnCancel);
              }
            });
    if (thread == null) {
      throw new RejectedExecutionException(
          "ThreadFactory declined to create a thread for this call");
    }
    threadHolder.set(thread);
    thread.start();
  }
}
