package io.github.sineaggi.grpc.bss.runtime;

import io.grpc.Context;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;

public final class BlockingCallDispatcher {

  private static final ThreadFactory DEFAULT_THREAD_FACTORY = resolveDefaultThreadFactory();

  private final ThreadFactory threadFactory;

  /** Dispatches onto {@link #defaultThreadFactory()}. */
  public BlockingCallDispatcher() {
    this(DEFAULT_THREAD_FACTORY);
  }

  public BlockingCallDispatcher(ThreadFactory threadFactory) {
    this.threadFactory = threadFactory;
  }

  /**
   * The factory used when none is supplied: {@code Thread.ofVirtual().factory()} on a JDK that
   * has virtual threads (21+), otherwise {@link Executors#defaultThreadFactory()}, one platform
   * thread per call. Resolved reflectively because this module is compiled for Java 8.
   */
  public static ThreadFactory defaultThreadFactory() {
    return DEFAULT_THREAD_FACTORY;
  }

  private static ThreadFactory resolveDefaultThreadFactory() {
    return resolveDefaultThreadFactory("java.lang.Thread$Builder");
  }

  /**
   * The lookup behind {@link #defaultThreadFactory()}, parameterised on the {@code Thread.Builder}
   * class name so a test on a JDK that has virtual threads can still exercise the fallback path
   * by naming a class that does not exist.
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
   * Runs {@code task} on a new thread from the injected {@link ThreadFactory}, propagating the
   * calling thread's {@link Context} (so downstream calls made by {@code task} see the same
   * ambient Context grpc attached for this RPC) and bridging Context cancellation to a real
   * {@link Thread#interrupt()} on that thread. This is the backstop for blocking work that
   * doesn't hit a cooperative cancellation checkpoint on its own (e.g. {@link
   * BlockingServerCall#hasNext()}/{@link BlockingServerCall#read()} or {@link
   * BlockingServerCall#write}, which already check for cancellation without needing an
   * interrupt) -- an interruptible blocking call (I/O, {@code Thread.sleep}, etc.) can now
   * actually be preempted when the RPC is canceled, instead of running to completion for
   * nothing.
   */
  public void dispatch(Runnable task) {
    // Context is thread-local, so it must be captured here, on the calling thread, before
    // spawning -- capturing it inside the new thread's task would just see Context.ROOT.
    Context context = Context.current();
    Thread thread =
        threadFactory.newThread(
            () -> {
              // Runs on the spawned thread itself, so that's the thread to interrupt.
              Thread self = Thread.currentThread();
              Context.CancellationListener interruptOnCancel = ctx -> self.interrupt();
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
    thread.start();
  }
}
