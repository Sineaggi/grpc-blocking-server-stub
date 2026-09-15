package io.github.sineaggi.grpc.bss.runtime;

import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Readiness-aware write path behind {@link BlockingServerCall#write}; not part of the public API.
 */
final class BlockingResponseWriter<RespT> {

  private final ServerCallStreamObserver<RespT> responseObserver;
  private final ReentrantLock lock = new ReentrantLock();
  private final Condition readyChanged = lock.newCondition();

  BlockingResponseWriter(StreamObserver<RespT> responseObserver) {
    this.responseObserver = (ServerCallStreamObserver<RespT>) responseObserver;
    this.responseObserver.setOnReadyHandler(
        () -> {
          lock.lock();
          try {
            readyChanged.signalAll();
          } finally {
            lock.unlock();
          }
        });
  }

  boolean write(RespT response) throws StatusException {
    lock.lock();
    try {
      while (!responseObserver.isReady() && !responseObserver.isCancelled()) {
        try {
          readyChanged.await();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw Status.CANCELLED.withCause(e).asException();
        }
      }
    } finally {
      lock.unlock();
    }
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
}
