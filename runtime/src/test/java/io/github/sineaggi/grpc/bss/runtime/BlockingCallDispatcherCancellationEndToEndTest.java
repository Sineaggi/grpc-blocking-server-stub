package io.github.sineaggi.grpc.bss.runtime;

import static org.junit.jupiter.api.Assertions.assertTrue;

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
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * Real-grpc regression test proving BlockingCallDispatcher's Context-cancellation-to-interrupt
 * bridge actually pre-empts a blocking handler when the client cancels the call, not just when
 * the handler happens to hit a cooperative checkpoint (BlockingServerCall.hasNext()/read(),
 * BlockingResponseWriter.write()).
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
  void clientCancellation_interruptsBlockingHandlerThread() throws Exception {
    String name = InProcessServerBuilder.generateName();
    BlockingCallDispatcher dispatcher = new BlockingCallDispatcher(Thread.ofVirtual().factory());
    CountDownLatch handlerStarted = new CountDownLatch(1);
    CountDownLatch handlerInterrupted = new CountDownLatch(1);

    // Mirrors what generated unary code now does: dispatch the handler body onto its own thread
    // via BlockingCallDispatcher, which propagates the per-call Context and bridges its
    // cancellation to Thread.interrupt().
    ServerServiceDefinition service =
        ServerServiceDefinition.builder("test")
            .addMethod(
                METHOD,
                ServerCalls.asyncUnaryCall(
                    (request, responseObserver) ->
                        dispatcher.dispatch(
                            () -> {
                              handlerStarted.countDown();
                              try {
                                Thread.sleep(30_000);
                                responseObserver.onNext(request);
                                responseObserver.onCompleted();
                              } catch (InterruptedException e) {
                                handlerInterrupted.countDown();
                              }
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
          handlerInterrupted.await(5, TimeUnit.SECONDS),
          "handler thread should have been interrupted when the client cancelled the call");
      assertTrue(clientDone.await(5, TimeUnit.SECONDS));
    } finally {
      channel.shutdownNow();
      server.shutdownNow();
    }
  }
}
