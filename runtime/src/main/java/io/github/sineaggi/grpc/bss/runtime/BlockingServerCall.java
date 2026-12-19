package io.github.sineaggi.grpc.bss.runtime;

import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;

/**
 * The blocking handle for every streaming RPC shape, the server mirror of grpc-java's {@code
 * BlockingClientCall}. For client-streaming and bidi calls ({@link #forInboundStream}) grpc pushes
 * inbound messages in through the package-private adapter {@link #inbound()} returns, on its own
 * callback thread, and the user's override pulls them out with {@link #read()} / {@link #hasNext()}
 * on the dispatched thread; for server-streaming calls ({@link #forOutboundOnly}) the request
 * arrived as a parameter and only {@link #write} is meaningful, which the {@code
 * BlockingServerCall<?, RespT>} type expresses the same way {@code BlockingClientCall<?, RespT>}
 * does on the client.
 *
 * <p>The surface deliberately mirrors grpc-java's v2 blocking <em>client</em> handle, {@code
 * io.grpc.stub.BlockingClientCall}: {@code read()} returns null once the stream has closed (so it
 * doubles as a loop condition), {@code hasNext()} peeks without consuming and throws the error
 * status, {@code write()} reports whether the peer is still listening. Its {@code halfClose()} and
 * {@code cancel()} have no server-side analogue -- returning from the override is the half-close.
 * The one intentional difference: where grpc's methods throw {@code InterruptedException}, these
 * map an interrupt to {@code StatusException(CANCELLED)}. RPC cancellation itself never arrives as
 * an interrupt: it is the Context being canceled, which grpc reports to this handle directly, so
 * {@code read()}, {@code hasNext()} and {@code write()} wake without one.
 *
 * <p>The inbound protocol has two channels with different rules, and the state under the lock
 * models them separately so each rule is enforced exactly:
 *
 * <ul>
 *   <li>Messages: with {@code disableAutoRequest()} and one {@code request(1)} per consumed
 *       message, grpc may deliver at most one unread message at a time. {@link #message} holds it.
 *   <li>Terminal: {@code onCompleted}/{@code onError} arrives at most once, and without a request,
 *       so it may land while a message is still unread. {@link #ended} (with {@link #error})
 *       records it.
 * </ul>
 *
 * <p>Publishers take the lock only for the instant it takes to set a field; a waiting reader has
 * released it inside {@code Condition.await()}, so grpc's callback thread never waits on handler
 * code. A delivery the protocol forbids fails loudly instead of being buffered or absorbed.
 */
public final class BlockingServerCall<ReqT, RespT> {

  private static final String OVER_DELIVERY =
      "Inbound message delivered while the previous one is still unread; "
          + "disableAutoRequest()/request(1) accounting is broken";
  private static final String DOUBLE_TERMINAL = "Inbound stream terminated twice";
  private static final String MESSAGE_AFTER_TERMINAL =
      "Inbound message delivered after the stream was terminated";

  private final ServerCallStreamObserver<RespT> responseObserver;
  private final BlockingResponseWriter<RespT> writer;
  private final StreamObserver<ReqT> inboundObserver = new Inbound();

  private final ReentrantLock lock = new ReentrantLock();
  private final Condition changed = lock.newCondition();

  /** The one unread message, or null. Guarded by {@link #lock}. */
  private @Nullable ReqT message;

  /** Whether the terminal event has arrived. Guarded by {@link #lock}; sticky once set. */
  private boolean ended;

  /** The error status if the stream ended in error, null for a clean end. Guarded by lock. */
  private @Nullable Status error;

  /**
   * Handle for client-streaming and bidi calls. Takes over inbound flow control: one {@code
   * request(1)} up front and one per consumed message, so at most one message is ever unread.
   */
  static <ReqT, RespT> BlockingServerCall<ReqT, RespT> forInboundStream(
      StreamObserver<RespT> responseObserver) {
    return new BlockingServerCall<>(responseObserver, true);
  }

  /**
   * Handle for server-streaming calls, the server mirror of {@code BlockingClientCall<?, RespT>}:
   * write-only, because grpc delivered the single request as a method parameter. The inbound side
   * is treated as already ended, so {@link #read()} returns null and {@link #hasNext()} false
   * immediately instead of waiting for a terminal event that never comes.
   */
  static <RespT> BlockingServerCall<?, RespT> forOutboundOnly(
      StreamObserver<RespT> responseObserver) {
    return new BlockingServerCall<Object, RespT>(responseObserver, false);
  }

  private BlockingServerCall(StreamObserver<RespT> responseObserver, boolean inbound) {
    if (!(responseObserver instanceof ServerCallStreamObserver)) {
      throw new IllegalArgumentException(
          "responseObserver must be the ServerCallStreamObserver grpc passed to the service method");
    }
    this.responseObserver = (ServerCallStreamObserver<RespT>) responseObserver;
    this.writer = new BlockingResponseWriter<>(responseObserver);
    if (inbound) {
      this.responseObserver.disableAutoRequest();
      this.responseObserver.request(1);
    } else {
      this.ended = true;
    }
  }

  /**
   * Blocks until the next inbound message is available and returns it, or returns {@code null} once
   * the client has half-closed. Throws the call's status if it failed or was cancelled, and {@code
   * CANCELLED} if the reading thread is interrupted while waiting (the interrupt flag is re-set).
   * After the stream has ended, every further call keeps returning null or throwing.
   *
   * <p>Concurrent readers are tolerated (each message goes to exactly one of them), but a {@link
   * #hasNext()} followed by a {@code read()} is only meaningful within one thread.
   */
  public @Nullable ReqT read() throws StatusException {
    ReqT value;
    boolean requestMore;
    lock.lock();
    try {
      awaitMessageOrEnd();
      if (message == null) {
        return endOfStream();
      }
      value = message;
      message = null;
      // Nothing more can arrive once the stream has ended, so don't ask for it.
      requestMore = !ended;
    } finally {
      lock.unlock();
    }
    // Outside the lock: under an in-process transport with a direct executor, request(1) can
    // deliver the next onNext synchronously on this very thread.
    if (requestMore) {
      responseObserver.request(1);
    }
    return value;
  }

  /** Blocks until it is known whether another message will arrive; never consumes one. */
  public boolean hasNext() throws StatusException {
    lock.lock();
    try {
      awaitMessageOrEnd();
      if (message != null) {
        return true;
      }
      endOfStream();
      return false;
    } finally {
      lock.unlock();
    }
  }

  /**
   * Sends {@code response}, blocking while the transport is not ready. Returns false, without
   * sending, once the call has been canceled, so a producer loop can stop. Safe to call from
   * several threads at once: writes are serialized, in whichever order the threads get their turn.
   * Throws {@code CANCELLED} if the writing thread is interrupted while waiting (the interrupt flag
   * is re-set).
   */
  public boolean write(RespT response) throws StatusException {
    return writer.write(response);
  }

  /**
   * The observer grpc hands inbound messages to; reachable only through {@link #inbound()}, so user
   * code holding the handle cannot inject messages into its own stream.
   */
  StreamObserver<ReqT> inbound() {
    return inboundObserver;
  }

  void onNext(ReqT value) {
    lock.lock();
    try {
      if (ended) {
        throw violation(MESSAGE_AFTER_TERMINAL);
      }
      if (message != null) {
        throw violation(OVER_DELIVERY);
      }
      message = value;
      changed.signalAll();
    } finally {
      lock.unlock();
    }
  }

  void onCompleted() {
    end(null);
  }

  void onError(Throwable t) {
    end(Status.fromThrowable(t));
  }

  /** Delegates grpc's inbound callbacks to the handle without widening its public surface. */
  private final class Inbound implements StreamObserver<ReqT> {
    @Override
    public void onNext(ReqT value) {
      BlockingServerCall.this.onNext(value);
    }

    @Override
    public void onError(Throwable t) {
      BlockingServerCall.this.onError(t);
    }

    @Override
    public void onCompleted() {
      BlockingServerCall.this.onCompleted();
    }
  }

  private void end(@Nullable Status status) {
    lock.lock();
    try {
      if (ended) {
        throw violation(DOUBLE_TERMINAL);
      }
      ended = true;
      error = status;
      changed.signalAll();
    } finally {
      lock.unlock();
    }
  }

  /**
   * A delivery the protocol forbids. grpc closes the call when the exception escapes the callback,
   * but nothing will ever complete this observer afterwards, so the violation has to terminate the
   * stream for the reader as well -- otherwise the reader blocks forever. Message-first ordering
   * still holds: an unread message is delivered before the status. Called with the lock held.
   */
  private IllegalStateException violation(String description) {
    if (!ended) {
      ended = true;
      error = Status.INTERNAL.withDescription(description);
      changed.signalAll();
    }
    return new IllegalStateException(description);
  }

  /** Waits until a message is available or the stream has ended. Called with the lock held. */
  private void awaitMessageOrEnd() throws StatusException {
    while (message == null && !ended) {
      try {
        changed.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw Status.CANCELLED.withCause(e).asException();
      }
    }
  }

  /** Only valid once {@link #ended} is set: throws the error status, or returns null. */
  private @Nullable ReqT endOfStream() throws StatusException {
    if (error != null) {
      throw error.asException();
    }
    return null;
  }
}
