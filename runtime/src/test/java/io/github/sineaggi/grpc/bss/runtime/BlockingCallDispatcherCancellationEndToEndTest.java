package io.github.sineaggi.grpc.bss.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.grpc.Context;

import io.grpc.CallOptions;
import io.grpc.ClientCall;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.ServerCalls;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/**
 * Real-grpc test of how a client cancellation reaches a dispatched handler: through the call's
 * {@link Context}, the same way grpc-java delivers it to any server handler, and never as a
 * {@link Thread#interrupt()} (which would, among other things, close any socket the handler's
 * virtual thread is blocked on).
 */
class BlockingCallDispatcherCancellationEndToEndTest {

  private static final MethodDescriptor.Marshaller<Integer> INT_MARSHALLER =
      new MethodDescriptor.Marshaller<Integer>() {
        @Override
        public InputStream stream(Integer value) {
          return new ByteArrayInputStream(String.valueOf(value).getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public Integer parse(InputStream stream) {
          try {
            return Integer.parseInt(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
          } catch (Exception e) {
            throw new RuntimeException(e);
          }
        }
      };

  private static final MethodDescriptor<Integer, Integer> METHOD =
      MethodDescriptor.<Integer, Integer>newBuilder()
          .setType(MethodDescriptor.MethodType.UNARY)
          .setFullMethodName("test/unary")
          .setRequestMarshaller(INT_MARSHALLER)
          .setResponseMarshaller(INT_MARSHALLER)
          .build();

  @Test
  void clientCancellation_cancelsTheHandlersContextWithoutInterruptingIt() throws Exception {
    String name = InProcessServerBuilder.generateName();
    ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    BlockingCallDispatcher dispatcher = new BlockingCallDispatcher(executor);
    CountDownLatch handlerStarted = new CountDownLatch(1);
    CountDownLatch handlerSawCancellation = new CountDownLatch(1);
    AtomicBoolean interrupted = new AtomicBoolean();

    // Mirrors what generated unary code does: dispatch the handler body via BlockingCallDispatcher,
    // which propagates the per-call Context.
    ServerServiceDefinition service =
        ServerServiceDefinition.builder("test")
            .addMethod(
                METHOD,
                ServerCalls.asyncUnaryCall(
                    (request, responseObserver) ->
                        dispatcher.dispatch(
                            () -> {
                              handlerStarted.countDown();
                              while (!Context.current().isCancelled()) {
                                Thread.onSpinWait();
                              }
                              // grpc cancels the Context on its own thread, so give any interrupt
                              // sent alongside it time to land.
                              try {
                                Thread.sleep(200);
                              } catch (InterruptedException e) {
                                interrupted.set(true);
                              }
                              handlerSawCancellation.countDown();
                            })))
            .build();

    Server server = InProcessServerBuilder.forName(name).addService(service).build().start();
    ManagedChannel channel = InProcessChannelBuilder.forName(name).build();
    try {
      ClientCall<Integer, Integer> clientCall = channel.newCall(METHOD, CallOptions.DEFAULT);
      CountDownLatch clientDone = new CountDownLatch(1);
      clientCall.start(
          new ClientCall.Listener<Integer>() {
            @Override
            public void onClose(Status status, Metadata trailers) {
              clientDone.countDown();
            }
          },
          new Metadata());
      clientCall.request(1);
      clientCall.sendMessage(1);
      clientCall.halfClose();

      assertTrue(handlerStarted.await(5, TimeUnit.SECONDS), "handler should have started");
      clientCall.cancel("test cancellation", null);

      assertTrue(
          handlerSawCancellation.await(5, TimeUnit.SECONDS),
          "handler's Context should be canceled when the client cancels the call");
      assertFalse(interrupted.get(), "the handler's thread must not be interrupted");
      assertTrue(clientDone.await(5, TimeUnit.SECONDS));
    } finally {
      channel.shutdownNow();
      server.shutdownNow();
      executor.close();
    }
  }
}
