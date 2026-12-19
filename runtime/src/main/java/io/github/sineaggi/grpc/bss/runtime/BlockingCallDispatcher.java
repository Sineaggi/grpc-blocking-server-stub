package io.github.sineaggi.grpc.bss.runtime;

import io.grpc.Context;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs each RPC's blocking method body off grpc's own callback thread -- which is also the thread
 * that delivers the inbound messages, readiness and cancellation the body is waiting for.
 *
 * <p>Cancellation is cooperative, as it is everywhere else in grpc-java: a canceled or expired RPC
 * cancels the propagated {@link Context}, which wakes {@link BlockingServerCall#read()}, {@link
 * BlockingServerCall#hasNext()} and {@link BlockingServerCall#write}, and cancels any grpc call the
 * body makes downstream. The body's thread is never interrupted: on a virtual thread an interrupt
 * closes any NIO channel the body is blocked on, a JDBC connection's socket for example. A body
 * that wants to stop early checks {@code Context.current().isCancelled()} or registers a listener.
 */
public final class BlockingCallDispatcher {

  private static final ThreadFactory DEFAULT_THREAD_FACTORY = resolveDefaultThreadFactory();

  private final Executor executor;

  /**
   * Dispatches each call onto a new thread of its own: a virtual thread on a JDK that has them
   * (21+), otherwise a platform thread.
   */
  public BlockingCallDispatcher() {
    this(threadPerTask(DEFAULT_THREAD_FACTORY));
  }

  /**
   * Dispatches each call onto {@code executor}, which must run tasks on threads other than the
   * submitting one, such as {@code Executors.newVirtualThreadPerTaskExecutor()} or a Spring {@code
   * TaskExecutor}. A bounded pool caps the number of concurrently running calls; calls beyond the
   * cap queue or are rejected as the executor decides.
   */
  public BlockingCallDispatcher(Executor executor) {
    this.executor = executor;
  }

  private static Executor threadPerTask(ThreadFactory threadFactory) {
    return task -> threadFactory.newThread(task).start();
  }

  /**
   * The factory behind the no-arg constructor: {@code Thread.ofVirtual().factory()} on a JDK that
   * has virtual threads (21+), otherwise {@link Executors#defaultThreadFactory()}. Resolved
   * reflectively because this module is compiled for Java 8.
   */
  static ThreadFactory defaultThreadFactory() {
    return DEFAULT_THREAD_FACTORY;
  }

  private static ThreadFactory resolveDefaultThreadFactory() {
    return resolveDefaultThreadFactory("java.lang.Thread$Builder");
  }

  /**
   * The lookup behind {@link #defaultThreadFactory()}, parameterized on the {@code Thread.Builder}
   * class name so a test on a JDK that has virtual threads can still exercise the fallback path by
   * naming a class that does not exist.
   */
  static ThreadFactory resolveDefaultThreadFactory(String threadBuilderClassName) {
    try {
      MethodHandles.Lookup lookup = MethodHandles.publicLookup();
      Class<?> builderType = Class.forName(threadBuilderClassName);
      Class<?> ofVirtualType = Class.forName(threadBuilderClassName + "$OfVirtual");
      MethodHandle ofVirtual =
          lookup.findStatic(Thread.class, "ofVirtual", MethodType.methodType(ofVirtualType));
      MethodHandle factory =
          lookup.findVirtual(builderType, "factory", MethodType.methodType(ThreadFactory.class));
      Object builder = ofVirtual.invoke();
      return (ThreadFactory) factory.invoke(builder);
    } catch (Throwable t) {
      // ClassNotFoundException / NoSuchMethodException on JDKs before 21; MethodHandle.invoke
      // declares Throwable, so this is the narrowest clause that compiles.
      return Executors.defaultThreadFactory();
    }
  }

  /**
   * Runs {@code task} on the executor, with the calling thread's {@link Context} attached -- the
   * Context grpc created for this RPC, carrying its deadline, cancellation and values.
   *
   * @param task the RPC body
   * @throws RejectedExecutionException if the executor rejects the task
   * @throws IllegalStateException if the executor tried to run the task on the calling thread
   *     before returning; the task is not run, since blocking there would stop grpc from delivering
   *     the very events the task waits for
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
