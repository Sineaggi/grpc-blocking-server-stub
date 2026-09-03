package io.github.sineaggi.grpc.bss.runtime;

import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

public final class BlockingServerCall<ReqT, RespT> implements StreamObserver<ReqT> {

  private final ServerCallStreamObserver<RespT> responseObserver;
  private final BlockingResponseWriter<RespT> writer;
  private final ReentrantLock lock = new ReentrantLock();
  private final Condition slotChanged = lock.newCondition();
  private Slot<ReqT> slot;

  public BlockingServerCall(StreamObserver<RespT> responseObserver) {
    this.responseObserver = (ServerCallStreamObserver<RespT>) responseObserver;
    this.writer = new BlockingResponseWriter<>(responseObserver);
    this.responseObserver.disableAutoRequest();
    this.responseObserver.request(1);
  }

  public ReqT read() throws StatusException {
    Slot<ReqT> s = awaitSlot();
    if (s.status != null) {
      throw s.status.asException();
    }
    if (s.end) {
      return null;
    }
    consumeSlot();
    responseObserver.request(1);
    return s.value;
  }

  public boolean hasNext() throws StatusException {
    Slot<ReqT> s = awaitSlot();
    if (s.status != null) {
      throw s.status.asException();
    }
    return !s.end;
  }

  public boolean write(RespT response) throws StatusException {
    return writer.write(response);
  }

  @Override
  public void onNext(ReqT value) {
    publish(new Slot<>(value, false, null));
  }

  @Override
  public void onCompleted() {
    publish(new Slot<>(null, true, null));
  }

  @Override
  public void onError(Throwable t) {
    publish(new Slot<>(null, true, Status.fromThrowable(t)));
  }

  private void publish(Slot<ReqT> newSlot) {
    lock.lock();
    try {
      while (slot != null) {
        try {
          slotChanged.await();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("Interrupted while delivering message", e);
        }
      }
      slot = newSlot;
      slotChanged.signalAll();
    } finally {
      lock.unlock();
    }
  }

  private Slot<ReqT> awaitSlot() throws StatusException {
    lock.lock();
    try {
      while (slot == null) {
        try {
          slotChanged.await();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw Status.CANCELLED.withCause(e).asException();
        }
      }
      return slot;
    } finally {
      lock.unlock();
    }
  }

  private void consumeSlot() {
    lock.lock();
    try {
      slot = null;
      slotChanged.signalAll();
    } finally {
      lock.unlock();
    }
  }

  private static final class Slot<T> {
    final T value;
    final boolean end;
    final Status status;

    Slot(T value, boolean end, Status status) {
      this.value = value;
      this.end = end;
      this.status = status;
    }
  }
}
