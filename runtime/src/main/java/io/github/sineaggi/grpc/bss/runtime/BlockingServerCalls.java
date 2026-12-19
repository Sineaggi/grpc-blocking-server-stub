package io.github.sineaggi.grpc.bss.runtime;

import io.grpc.MethodDescriptor;
import io.grpc.ServerMethodDefinition;
import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.ServerCalls;
import io.grpc.stub.StreamObserver;
import java.util.concurrent.CancellationException;
import java.util.concurrent.RejectedExecutionException;

/**
 * Bridges from grpc-java's async {@link StreamObserver} server contract to plain blocking method
 * bodies, the way {@code io.grpc.stub.ServerCalls} bridges to async ones and {@code
 * io.grpc.kotlin.ServerCalls} to coroutines. Generated code calls the {@code
 * *ServerMethodDefinition} factories from its {@code bindService}; the observer-level {@code *Call}
 * methods are public so a hand-written async {@code ImplBase} can make a single method blocking.
 *
 * <p>Every method body is dispatched onto a thread from the {@link BlockingCallDispatcher} rather
 * than run on grpc's per-call executor: that executor is serialized per call, so a body blocking on
 * it would starve its own inbound messages and readiness signals.
 *
 * <p>The {@code responseObserver} handed to the three streaming bridges must be the one grpc passed
 * to the service method (a {@code ServerCallStreamObserver}), because the handle they build takes
 * over readiness and inbound flow control on it; {@link #unaryCall} has no such requirement.
 */
public final class BlockingServerCalls {

  private BlockingServerCalls() {}

  /** A unary RPC: request in, response out. */
  @FunctionalInterface
  public interface UnaryMethod<ReqT, RespT> {
    /**
     * Handles one request and returns its response. Throwing {@link StatusException} fails the RPC
     * with that exact status and trailers; any other throwable maps through the shared catch chain.
     */
    RespT invoke(ReqT request) throws StatusException, InterruptedException;
  }

  /** A server-streaming RPC: request in, responses written to the (write-only) handle. */
  @FunctionalInterface
  public interface ServerStreamingMethod<ReqT, RespT> {
    /**
     * Handles one request, writing each response with {@code call.write(...)}. Returning completes
     * the RPC; the request half of the handle is erased to {@code ?} because grpc already delivered
     * the single request as a parameter.
     */
    void invoke(ReqT request, BlockingServerCall<?, RespT> call)
        throws StatusException, InterruptedException;
  }

  /** A client-streaming RPC: requests read from the handle, one response returned. */
  @FunctionalInterface
  public interface ClientStreamingMethod<ReqT, RespT> {
    /**
     * Reads the inbound messages with {@code call.read()} until it returns {@code null} (the client
     * half-closed), then returns the single response. The response half of the handle is erased to
     * {@code ?} because the response goes back as the return value.
     */
    RespT invoke(BlockingServerCall<ReqT, ?> call) throws StatusException, InterruptedException;
  }

  /** A bidi RPC: read and write on the same handle in whatever order the RPC needs. */
  @FunctionalInterface
  public interface BidiStreamingMethod<ReqT, RespT> {
    /**
     * Reads and writes on the same handle in whatever order the RPC needs; returning completes the
     * RPC. Both halves of the handle stay live.
     */
    void invoke(BlockingServerCall<ReqT, RespT> call) throws StatusException, InterruptedException;
  }

  // ---- definition-level factories (the io.grpc.kotlin.ServerCalls analogues) ----

  /**
   * Binds one unary RPC: the definition generated {@code bindService} adds for a {@code rpc Foo(A)
   * returns (B)} method. Each call runs {@code method} on a thread from {@code dispatcher} and
   * sends its return value, or the status its exception maps to.
   */
  public static <ReqT, RespT> ServerMethodDefinition<ReqT, RespT> unaryServerMethodDefinition(
      BlockingCallDispatcher dispatcher,
      MethodDescriptor<ReqT, RespT> descriptor,
      UnaryMethod<ReqT, RespT> method) {
    return ServerMethodDefinition.create(
        descriptor,
        ServerCalls.asyncUnaryCall(
            (request, responseObserver) ->
                unaryCall(dispatcher, request, responseObserver, method)));
  }

  /**
   * Binds one server-streaming RPC: the definition generated {@code bindService} adds for a {@code
   * returns (stream B)} method. Each call runs {@code method} on a thread from {@code dispatcher},
   * completing the RPC when it returns.
   */
  public static <ReqT, RespT>
      ServerMethodDefinition<ReqT, RespT> serverStreamingServerMethodDefinition(
          BlockingCallDispatcher dispatcher,
          MethodDescriptor<ReqT, RespT> descriptor,
          ServerStreamingMethod<ReqT, RespT> method) {
    return ServerMethodDefinition.create(
        descriptor,
        ServerCalls.asyncServerStreamingCall(
            (request, responseObserver) ->
                serverStreamingCall(dispatcher, request, responseObserver, method)));
  }

  /**
   * Binds one client-streaming RPC: the definition generated {@code bindService} adds for a {@code
   * rpc Foo(stream A) returns (B)} method. Each call runs {@code method} on a thread from {@code
   * dispatcher} and sends its return value once it stops reading.
   */
  public static <ReqT, RespT>
      ServerMethodDefinition<ReqT, RespT> clientStreamingServerMethodDefinition(
          BlockingCallDispatcher dispatcher,
          MethodDescriptor<ReqT, RespT> descriptor,
          ClientStreamingMethod<ReqT, RespT> method) {
    return ServerMethodDefinition.create(
        descriptor,
        ServerCalls.asyncClientStreamingCall(
            responseObserver -> clientStreamingCall(dispatcher, responseObserver, method)));
  }

  /**
   * Binds one bidi RPC: the definition generated {@code bindService} adds for a {@code rpc
   * Foo(stream A) returns (stream B)} method. Each call runs {@code method} on a thread from {@code
   * dispatcher}, completing the RPC when it returns.
   */
  public static <ReqT, RespT>
      ServerMethodDefinition<ReqT, RespT> bidiStreamingServerMethodDefinition(
          BlockingCallDispatcher dispatcher,
          MethodDescriptor<ReqT, RespT> descriptor,
          BidiStreamingMethod<ReqT, RespT> method) {
    return ServerMethodDefinition.create(
        descriptor,
        ServerCalls.asyncBidiStreamingCall(
            responseObserver -> bidiStreamingCall(dispatcher, responseObserver, method)));
  }

  // ---- observer-level bridges (the io.grpc.stub.ServerCalls.async*Call analogues) ----

  /**
   * Bridges one unary call: dispatches {@code method} onto a thread from {@code dispatcher}, then
   * sends its return value and completes. Unlike the streaming bridges, {@code responseObserver}
   * may be any {@link StreamObserver}. A refused dispatch fails the RPC with {@code UNAVAILABLE},
   * and an executor that tries to run the body on grpc's thread fails it with {@code INTERNAL}.
   */
  public static <ReqT, RespT> void unaryCall(
      BlockingCallDispatcher dispatcher,
      ReqT request,
      StreamObserver<RespT> responseObserver,
      UnaryMethod<ReqT, RespT> method) {
    dispatch(
        dispatcher,
        responseObserver,
        () -> {
          responseObserver.onNext(requireResponse(method.invoke(request)));
          responseObserver.onCompleted();
        });
  }

  /**
   * Bridges one server-streaming call: builds the write-only handle, then dispatches {@code method}
   * onto a thread from {@code dispatcher} and completes when it returns. The handle is built before
   * returning because {@code setOnReadyHandler} is only legal until then, so {@code
   * responseObserver} must be the {@code ServerCallStreamObserver} grpc passed in.
   */
  public static <ReqT, RespT> void serverStreamingCall(
      BlockingCallDispatcher dispatcher,
      ReqT request,
      StreamObserver<RespT> responseObserver,
      ServerStreamingMethod<ReqT, RespT> method) {
    // Built here, on grpc's thread, not inside the dispatched body: the handle's writer calls
    // setOnReadyHandler(), which grpc only allows before the service method returns.
    BlockingServerCall<?, RespT> call = BlockingServerCall.forOutboundOnly(responseObserver);
    dispatch(
        dispatcher,
        responseObserver,
        () -> {
          method.invoke(request, call);
          responseObserver.onCompleted();
        });
  }

  /**
   * Bridges one client-streaming call: builds the handle, dispatches {@code method} onto a thread
   * from {@code dispatcher}, and returns the observer grpc should push inbound messages into. The
   * handle is built before returning because {@code setOnReadyHandler} and {@code
   * disableAutoRequest} are only legal until then, so {@code responseObserver} must be the {@code
   * ServerCallStreamObserver} grpc passed in.
   */
  public static <ReqT, RespT> StreamObserver<ReqT> clientStreamingCall(
      BlockingCallDispatcher dispatcher,
      StreamObserver<RespT> responseObserver,
      ClientStreamingMethod<ReqT, RespT> method) {
    // Same constraint as above, plus disableAutoRequest() has the same before-return rule.
    BlockingServerCall<ReqT, RespT> call = BlockingServerCall.forInboundStream(responseObserver);
    dispatch(
        dispatcher,
        responseObserver,
        () -> {
          responseObserver.onNext(requireResponse(method.invoke(call)));
          responseObserver.onCompleted();
        });
    return call.inbound();
  }

  /**
   * Bridges one bidi call: builds the handle, dispatches {@code method} onto a thread from {@code
   * dispatcher}, and returns the observer grpc should push inbound messages into. Same
   * before-return constraint as {@link #clientStreamingCall}, so {@code responseObserver} must be
   * the {@code ServerCallStreamObserver} grpc passed in.
   */
  public static <ReqT, RespT> StreamObserver<ReqT> bidiStreamingCall(
      BlockingCallDispatcher dispatcher,
      StreamObserver<RespT> responseObserver,
      BidiStreamingMethod<ReqT, RespT> method) {
    BlockingServerCall<ReqT, RespT> call = BlockingServerCall.forInboundStream(responseObserver);
    dispatch(
        dispatcher,
        responseObserver,
        () -> {
          method.invoke(call);
          responseObserver.onCompleted();
        });
    return call.inbound();
  }

  /**
   * The status a not-overridden default method throws. One helper covers every shape because on the
   * blocking side "unimplemented" is always just a thrown exception (upstream's streaming variant
   * exists only to also return a no-op observer). Returned rather than thrown so a default method
   * with a return type can write {@code throw unimplementedCall(...)}. The text matches {@code
   * ServerCalls.asyncUnimplementedUnaryCall} exactly.
   */
  public static StatusException unimplementedCall(MethodDescriptor<?, ?> method) {
    return Status.UNIMPLEMENTED
        .withDescription("Method " + method.getFullMethodName() + " is unimplemented")
        .asException();
  }

  // ---- shared mechanics ----

  /**
   * The API is {@code @NullMarked}, so a null response is a contract violation; without this check
   * it would surface from protobuf's marshaller as an INTERNAL with no hint of the cause. Thrown as
   * a {@code StatusException} so it takes the same pass-through path as any other status the body
   * raises.
   */
  private static <RespT> RespT requireResponse(RespT response) throws StatusException {
    if (response == null) {
      throw Status.INTERNAL
          .withDescription("blocking method returned null instead of a response message")
          .asException();
    }
    return response;
  }

  /** A dispatched method body: the user's override plus the sends that follow it. */
  private interface Body {
    void run() throws StatusException, InterruptedException;
  }

  private static void dispatch(
      BlockingCallDispatcher dispatcher, StreamObserver<?> responseObserver, Body body) {
    try {
      dispatcher.dispatch(() -> run(responseObserver, body));
    } catch (RejectedExecutionException e) {
      report(responseObserver, Status.UNAVAILABLE.withCause(e).asRuntimeException());
    } catch (IllegalStateException e) {
      // The executor tried to run the body inline; see BlockingCallDispatcher.dispatch.
      report(
          responseObserver,
          Status.INTERNAL.withDescription(e.getMessage()).withCause(e).asRuntimeException());
    }
  }

  /**
   * Runs a body on the dispatched thread and turns whatever escapes it into the RPC's outcome.
   * Order matters: {@code CancellationException} and {@code StatusRuntimeException} are {@link
   * RuntimeException} subtypes, so they must precede the generic {@code RuntimeException} clause.
   *
   * <p>{@code InterruptedException} is caught alongside {@code CancellationException}. The
   * dispatcher never interrupts a body, so an interrupt comes from the body's own code or from its
   * executor shutting down; either way the body was told to stop, and it gets the same {@code
   * Status.CANCELLED} as the cooperative checkpoints in {@link BlockingServerCall} give it. The
   * interrupt flag is re-set first, as a well-behaved catcher of InterruptedException should.
   *
   * <p>{@code StatusException}/{@code StatusRuntimeException} pass through {@code onError}
   * unchanged so their original status and any trailers survive intact. Any other unchecked
   * exception maps through {@code Status.fromThrowable(e)}, which falls back to {@code
   * Status.UNKNOWN} with the exception as its cause -- not a hardcoded {@code Status.INTERNAL} --
   * so a downstream {@code ServerInterceptor} can still remap it (this mirrors grpc-kotlin's {@code
   * ServerCalls.serverCallListener} exception handling).
   *
   * <p>{@code Error} gets its own clause, last and broader than the {@code RuntimeException}
   * catch-all: report it as {@code Status.UNKNOWN} the same way, then rethrow it rather than
   * swallow it. Dispatching onto our own thread steps outside grpc-java's own {@code catch
   * (Throwable)} safety net around invoking a service method (see {@code
   * ServerImpl.JumpToApplicationThreadServerStreamListener.internalClose}), which would otherwise
   * be what turns an escaped {@code Error} into a real status instead of an RPC that hangs.
   * Rethrowing after reporting mirrors grpc-java's own "close, then rethrow" pattern (see {@code
   * ServerCallImpl.sendMessageInternal}'s {@code catch (Error e)}) so the RPC still resolves for
   * the client without suppressing whatever visibility the JVM's default uncaught-exception
   * handling on the dispatched thread would otherwise give it.
   *
   * <p>Every reporting send goes through {@link #report}, because {@code onError} on an already
   * closed call throws {@code IllegalStateException}: unguarded, that would replace the outcome
   * being reported and, in the {@code Error} arm, the deliberate rethrow of the original {@code
   * Error}.
   */
  private static void run(StreamObserver<?> responseObserver, Body body) {
    try {
      body.run();
    } catch (CancellationException e) {
      report(responseObserver, Status.CANCELLED.withCause(e).asRuntimeException());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      report(responseObserver, Status.CANCELLED.withCause(e).asRuntimeException());
    } catch (StatusException e) {
      report(responseObserver, e);
    } catch (StatusRuntimeException e) {
      report(responseObserver, e);
    } catch (RuntimeException e) {
      report(responseObserver, Status.fromThrowable(e).asRuntimeException());
    } catch (Error e) {
      report(responseObserver, Status.fromThrowable(e).asRuntimeException());
      throw e;
    }
  }

  /** Reports a failure status; a call that is already closed has nothing left to report to. */
  private static void report(StreamObserver<?> responseObserver, Throwable status) {
    try {
      responseObserver.onError(status);
    } catch (RuntimeException ignored) {
      // Already closed (grpc throws IllegalStateException); the RPC has resolved either way.
    }
  }
}
