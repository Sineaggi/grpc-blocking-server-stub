package io.github.sineaggi.grpc.bss.runtime;

import io.grpc.Context;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs each RPC's blocking method body on the {@link Executor} passed to the generated base
 * class, so that blocking work never occupies grpc's own callback thread -- which is also the
 * thread that delivers the inbound messages, readiness and cancellation the body is waiting for.
 *
 * <p>Cancellation is cooperative, as it is everywhere else in grpc-java: a canceled or expired
 * RPC cancels the propagated {@link Context}, which wakes {@link BlockingServerCall} and {@link
 * BlockingResponseWriter} and cancels any grpc call the body makes downstream. The body's thread is
 * never interrupted.
 */
public final class BlockingCallDispatcher {

  private final Executor executor;

  public BlockingCallDispatcher(Executor executor) {
    this.executor = executor;
  }

  /**
   * Runs {@code task} on the executor, with the calling thread's {@link Context} attached -- the
   * Context grpc created for this RPC, carrying its deadline, cancellation and values.
   *
   * @param task the RPC body
   * @throws RejectedExecutionException if the executor rejects the task
   * @throws IllegalStateException if the executor tried to run the task on the calling thread
   *     before returning; the task is not run, since blocking there would stop grpc from
   *     delivering the very events the task waits for
   */
  public void dispatch(Runnable task) {
    // Context is thread-local, so it is captured here, on grpc's thread, not inside the task.
    Context context = Context.current();
    Thread caller = Thread.currentThread();
    AtomicBoolean executing = new AtomicBoolean(true);
    AtomicBoolean ranInline = new AtomicBoolean(false);
    try {
      executor.execute(
          () -> {
            if (Thread.currentThread() == caller && executing.get()) {
              ranInline.set(true);
              return;
            }
            context.run(task);
          });
    } finally {
      executing.set(false);
    }
    if (ranInline.get()) {
      throw new IllegalStateException(
          "The executor ran the RPC body on grpc's calling thread; pass an executor that runs "
              + "each task on another thread, such as Executors.newVirtualThreadPerTaskExecutor()");
    }
  }
}
