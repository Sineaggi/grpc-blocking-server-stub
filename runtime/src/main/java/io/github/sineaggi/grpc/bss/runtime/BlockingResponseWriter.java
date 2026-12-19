package io.github.sineaggi.grpc.bss.runtime;

import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Readiness-aware write path behind {@link BlockingServerCall#write}; not part of the public API.
 *
 * <p>Safe to call from several threads at once: writes are serialized, because grpc's {@link
 * StreamObserver} allows only one call at a time. Messages written concurrently from different
 * threads go out in whichever order the threads get their turn.
 */
final class BlockingResponseWriter<RespT> {

  private final ServerCallStreamObserver<RespT> responseObserver;

  /**
   * Held for a writer's whole turn -- waiting for readiness, then onNext -- so writes never
   * overlap.
   */
  private final ReentrantLock writeLock = new ReentrantLock();

  /**
   * Guards only the readiness wait. Separate from {@link #writeLock} so grpc's onReady/onCancel
   * callbacks, which run on grpc's own thread, never wait behind a write in progress. Lock order is
   * always writeLock, then lock; the callbacks take only lock.
   */
  private final ReentrantLock lock = new ReentrantLock();

  private final Condition readyChanged = lock.newCondition();

  BlockingResponseWriter(StreamObserver<RespT> responseObserver) {
    this.responseObserver = (ServerCallStreamObserver<RespT>) responseObserver;
    // A writer waiting for readiness has to wake on cancellation too: a canceled stream never
    // becomes ready again. Registering a cancel handler also stops grpc from throwing out of
    // onNext() once the call is canceled; write() reports that case by returning false instead.
    this.responseObserver.setOnReadyHandler(this::signalChange);
    this.responseObserver.setOnCancelHandler(this::signalChange);
  }

  private void signalChange() {
    lock.lock();
    try {
      readyChanged.signalAll();
    } finally {
      lock.unlock();
    }
  }

  /**
   * Sends {@code response}, first waiting -- behind any other thread's write, then for the stream
   * to be ready -- if necessary.
   *
   * @return true if the message was handed to grpc; false, without sending, if the call has been
   *     canceled, including while this method was waiting
   * @throws StatusException {@code CANCELLED} if the calling thread is interrupted before or while
   *     waiting (the interrupt flag is re-set); or the status of a failure inside grpc's {@code
   *     onNext}
   */
  boolean write(RespT response) throws StatusException {
    try {
      writeLock.lockInterruptibly();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw Status.CANCELLED.withCause(e).asException();
    }
    try {
      awaitReadyOrCancelled();
      if (responseObserver.isCancelled()) {
        return false;
      }
      try {
        responseObserver.onNext(response);
      } catch (RuntimeException e) {
        throw Status.fromThrowable(e).asException();
      }
      return true;
    } finally {
      writeLock.unlock();
    }
  }

  private void awaitReadyOrCancelled() throws StatusException {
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
  }
}
