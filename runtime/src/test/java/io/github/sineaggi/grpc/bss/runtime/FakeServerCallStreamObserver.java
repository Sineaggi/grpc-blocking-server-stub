package io.github.sineaggi.grpc.bss.runtime;

import io.grpc.stub.ServerCallStreamObserver;
import java.util.ArrayList;
import java.util.List;

final class FakeServerCallStreamObserver<V> extends ServerCallStreamObserver<V> {
  final List<V> values = new ArrayList<>();
  boolean completed;
  Throwable error;
  volatile boolean cancelled;
  RuntimeException throwOnNextException;
  final List<Integer> requestCalls = new ArrayList<>();
  int disableAutoRequestCallCount;

  @Override
  public void onNext(V value) {
    if (throwOnNextException != null) {
      throw throwOnNextException;
    }
    values.add(value);
  }

  @Override
  public void onError(Throwable t) {
    error = t;
  }

  @Override
  public void onCompleted() {
    completed = true;
  }

  @Override
  public boolean isCancelled() {
    return cancelled;
  }

  @Override
  public void setOnCancelHandler(Runnable onCancelHandler) {}

  @Override
  public void setCompression(String compression) {}

  @Override
  public boolean isReady() {
    return true;
  }

  @Override
  public void setOnReadyHandler(Runnable onReadyHandler) {}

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
