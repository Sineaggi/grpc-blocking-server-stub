package grpcvt.runtime;

import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;

public final class BlockingServerCall<ReqT, RespT> implements StreamObserver<ReqT> {

  private final ServerCallStreamObserver<RespT> responseObserver;
  private final Object lock = new Object();
  private Slot<ReqT> slot;

  public BlockingServerCall(StreamObserver<RespT> responseObserver) {
    this.responseObserver = (ServerCallStreamObserver<RespT>) responseObserver;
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
    if (responseObserver.isCancelled()) {
      return false;
    }
    try {
      responseObserver.onNext(response);
    } catch (RuntimeException e) {
      throw Status.fromThrowable(e).asException();
    }
    return true;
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
    synchronized (lock) {
      while (slot != null) {
        try {
          lock.wait();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("Interrupted while delivering message", e);
        }
      }
      slot = newSlot;
      lock.notifyAll();
    }
  }

  private Slot<ReqT> awaitSlot() throws StatusException {
    synchronized (lock) {
      while (slot == null) {
        try {
          lock.wait();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw Status.CANCELLED.withCause(e).asException();
        }
      }
      return slot;
    }
  }

  private void consumeSlot() {
    synchronized (lock) {
      slot = null;
      lock.notifyAll();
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
