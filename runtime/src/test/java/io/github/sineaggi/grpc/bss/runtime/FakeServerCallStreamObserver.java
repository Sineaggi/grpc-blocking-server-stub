package io.github.sineaggi.grpc.bss.runtime;

import io.grpc.stub.ServerCallStreamObserver;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

class FakeServerCallStreamObserver<V> extends ServerCallStreamObserver<V> {
  final List<V> values = new ArrayList<>();
  boolean completed;
  Throwable error;
  final AtomicBoolean cancelled = new AtomicBoolean();
  RuntimeException throwOnNextException;
  RuntimeException throwOnErrorException;
  final List<Integer> requestCalls = new ArrayList<>();
  int disableAutoRequestCallCount;
  final AtomicBoolean ready = new AtomicBoolean(true);
  private final AtomicReference<Runnable> onReadyHandler = new AtomicReference<>();
  private final AtomicReference<Runnable> onCancelHandler = new AtomicReference<>();

  @Override
  public void onNext(V value) {
    if (throwOnNextException != null) {
      throw throwOnNextException;
    }
    values.add(value);
  }

  @Override
  public void onError(Throwable t) {
    if (throwOnErrorException != null) {
      throw throwOnErrorException;
    }
    error = t;
  }

  @Override
  public void onCompleted() {
    completed = true;
  }

  @Override
  public boolean isCancelled() {
    return cancelled.get();
  }

  @Override
  public void setOnCancelHandler(Runnable onCancelHandler) {
    this.onCancelHandler.set(onCancelHandler);
  }

  /**
   * Simulates grpc canceling the call: marks it canceled, then fires the onCancelHandler if any.
   */
  void cancel() {
    cancelled.set(true);
    Runnable handler = onCancelHandler.get();
    if (handler != null) {
      handler.run();
    }
  }

  @Override
  public void setCompression(String compression) {}

  @Override
  public boolean isReady() {
    return ready.get();
  }

  @Override
  public void setOnReadyHandler(Runnable onReadyHandler) {
    this.onReadyHandler.set(onReadyHandler);
  }

  /** Simulates the stream becoming ready again, firing the registered onReadyHandler if any. */
  void setReady(boolean isReady) {
    ready.set(isReady);
    Runnable handler = onReadyHandler.get();
    if (isReady && handler != null) {
      handler.run();
    }
  }

  /**
   * Whether anything has registered an onReadyHandler yet (BlockingResponseWriter does, in its
   * constructor).
   */
  boolean hasOnReadyHandler() {
    return onReadyHandler.get() != null;
  }

  @Override
  public void disableAutoInboundFlowControl() {}

  @Override
  public void disableAutoRequest() {
    disableAutoRequestCallCount++;
  }

  @Override
  public void request(int count) {
    requestCalls.add(count);
  }

  @Override
  public void setMessageCompression(boolean enable) {}
}
