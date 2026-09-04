package io.github.sineaggi.grpc.bss.runtime;

import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;

/**
 * The blocking handle for client-streaming and bidi calls: grpc pushes inbound messages in through
 * the {@link StreamObserver} side on its own callback thread, and the user's override pulls them
 * out with {@link #read()} / {@link #hasNext()} on the dispatched thread.
 *
 * <p>The surface deliberately mirrors grpc-java's v2 blocking <em>client</em> handle, {@code
 * io.grpc.stub.BlockingClientCall}: {@code read()} returns null once the stream has closed (so it
 * doubles as a loop condition), {@code hasNext()} peeks without consuming and throws the error
 * status, {@code write()} reports whether the peer is still listening. Its {@code halfClose()} and
 * {@code cancel()} have no server-side analogue -- returning from the override is the half-close.
 * The one intentional difference: where grpc's methods throw {@code InterruptedException}, these
 * map an interrupt to {@code StatusException(CANCELLED)}, because {@link BlockingCallDispatcher}
 * delivers RPC cancellation to the reading thread as an interrupt.
 *
 * <p>The inbound protocol has two channels with different rules, and they are modelled as two
 * separate one-shot cells rather than one queue, so that each rule is enforced exactly:
 *
 * <ul>
 *   <li>Messages: with {@code disableAutoRequest()} and one {@code request(1)} per consumed
 *       message, grpc may deliver at most one unread message at a time. {@link #nextMessage} is
 *       that one message's cell; it is replaced by a fresh cell when consumed.
 *   <li>Terminal: {@code onCompleted}/{@code onError} arrives at most once, and without a request,
 *       so it may land while a message is still unread. {@link #terminal} is its cell.
 * </ul>
 *
 * <p>Publishing is a non-blocking {@code complete()}, so grpc's thread is never parked here. A
 * {@code complete()} that returns false is a delivery the protocol forbids, and fails loudly.
 * {@link CompletableFuture} is used purely as a completion cell: nothing is scheduled on any
 * executor, and the reader waits with an interruptible {@code get()}.
 */
public final class BlockingServerCall<ReqT, RespT> implements StreamObserver<ReqT> {

  private static final String OVER_DELIVERY =
      "Inbound message delivered while the previous one is still unread; "
          + "disableAutoRequest()/request(1) accounting is broken";
  private static final String DOUBLE_TERMINAL = "Inbound stream terminated twice";
  private static final String MESSAGE_AFTER_TERMINAL =
      "Inbound message delivered after the stream was terminated";

  private final ServerCallStreamObserver<RespT> responseObserver;
  private final BlockingResponseWriter<RespT> writer;
  private final AtomicReference<CompletableFuture<ReqT>> nextMessage =
      new AtomicReference<>(new CompletableFuture<>());

  /** Completed with {@code null} on clean completion, or with the status on error. */
  private final CompletableFuture<@Nullable Status> terminal = new CompletableFuture<>();

  public BlockingServerCall(StreamObserver<RespT> responseObserver) {
    this.responseObserver = (ServerCallStreamObserver<RespT>) responseObserver;
    this.writer = new BlockingResponseWriter<>(responseObserver);
    this.responseObserver.disableAutoRequest();
    this.responseObserver.request(1);
  }

  /**
   * Blocks until the next inbound message is available and returns it, or returns {@code null}
   * once the client has half-closed. Throws the call's status if it failed or was cancelled, and
   * {@code CANCELLED} if the reading thread is interrupted while waiting (the interrupt flag is
   * re-set). After the stream has ended, every further call keeps returning null or throwing.
   *
   * <p>Concurrent readers are tolerated (each message goes to exactly one of them), but a {@link
   * #hasNext()} followed by a {@code read()} is only meaningful within one thread.
   */
  public @Nullable ReqT read() throws StatusException {
    while (true) {
      CompletableFuture<ReqT> message = nextMessage.get();
      awaitMessageOrTerminal(message);
      if (!message.isDone()) {
        return endOfStream();
      }
      // Swap in the next cell before requesting, so the delivery that request(1) permits can
      // only ever land in the fresh cell. The CAS also makes concurrent readers safe: exactly
      // one of them consumes this message, the rest go round again for the next one.
      if (nextMessage.compareAndSet(message, new CompletableFuture<>())) {
        // Skip the request once the stream has ended: nothing more can arrive. Not atomic with
        // the terminal's completion, but a terminal landing in between just means one harmless
        // extra request, which grpc ignores.
        if (!terminal.isDone()) {
          responseObserver.request(1);
        }
        return message.join();
      }
    }
  }

  /** Blocks until it is known whether another message will arrive; never consumes one. */
  public boolean hasNext() throws StatusException {
    CompletableFuture<ReqT> message = nextMessage.get();
    awaitMessageOrTerminal(message);
    if (message.isDone()) {
      return true;
    }
    endOfStream();
    return false;
  }

  public boolean write(RespT response) throws StatusException {
    return writer.write(response);
  }

  @Override
  public void onNext(ReqT value) {
    if (terminal.isDone()) {
      throw violation(MESSAGE_AFTER_TERMINAL);
    }
    if (!nextMessage.get().complete(value)) {
      throw violation(OVER_DELIVERY);
    }
  }

  @Override
  public void onCompleted() {
    if (!terminal.complete(null)) {
      throw violation(DOUBLE_TERMINAL);
    }
  }

  @Override
  public void onError(Throwable t) {
    if (!terminal.complete(Status.fromThrowable(t))) {
      throw violation(DOUBLE_TERMINAL);
    }
  }

  /**
   * A delivery the protocol forbids. grpc closes the call when the exception escapes the
   * callback, but nothing will ever complete this observer afterwards, so the violation has to
   * terminate the stream for the reader as well -- otherwise a reader not wired through
   * BlockingCallDispatcher (whose cancellation bridge would interrupt it) blocks forever.
   * Message-first ordering still holds: an unread message is delivered before the status.
   */
  private IllegalStateException violation(String message) {
    terminal.complete(Status.INTERNAL.withDescription(message));
    return new IllegalStateException(message);
  }

  /** Returns normally when {@code message} or {@link #terminal} is done, whichever comes first. */
  private void awaitMessageOrTerminal(CompletableFuture<ReqT> message) throws StatusException {
    if (message.isDone() || terminal.isDone()) {
      return;
    }
    try {
      CompletableFuture.anyOf(message, terminal).get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw Status.CANCELLED.withCause(e).asException();
    } catch (ExecutionException e) {
      throw new AssertionError("cells are only ever completed normally", e);
    }
  }

  /** Only valid once {@link #terminal} is done: throws the error status, or returns null. */
  private @Nullable ReqT endOfStream() throws StatusException {
    Status status = terminal.join();
    if (status != null) {
      throw status.asException();
    }
    return null;
  }
}
