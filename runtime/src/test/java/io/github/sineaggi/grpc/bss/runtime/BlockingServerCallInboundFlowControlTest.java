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
import io.grpc.StatusException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.ServerCalls;
import io.grpc.stub.StreamObserver;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Real-grpc regression test for BlockingServerCall's inbound flow control: with
 * disableAutoRequest() + request(1)-per-read, the transport must deliver no more messages than the
 * handler asked for. An over-delivery today fails the RPC as UNKNOWN (BlockingServerCall rejects
 * it) rather than parking a thread as an older version did, but the fake test double used elsewhere
 * in this package doesn't model transport-level flow control at all, so only a real in-process
 * grpc-java server/channel can catch a regression in the request accounting.
 */
class BlockingServerCallInboundFlowControlTest {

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
          .setType(MethodDescriptor.MethodType.CLIENT_STREAMING)
          .setFullMethodName("test/clientStream")
          .setRequestMarshaller(INT_MARSHALLER)
          .setResponseMarshaller(INT_MARSHALLER)
          .build();

  @Test
  void handlerThatStopsReadingEarly_isDeliveredNoMoreThanItRequested() throws Exception {
    String name = InProcessServerBuilder.generateName();

    // Mirrors the shape of real generated client-streaming bridge code: read exactly one
    // message, send a response, complete -- deliberately not draining everything the client
    // sends. This is ordinary, legal server behavior, not misuse.
    AtomicInteger delivered = new AtomicInteger();
    ServerServiceDefinition service =
        ServerServiceDefinition.builder("test")
            .addMethod(
                METHOD,
                ServerCalls.asyncClientStreamingCall(
                    responseObserver -> {
                      BlockingServerCall<Integer, Integer> call =
                          BlockingServerCall.forInboundStream(responseObserver);
                      Thread.ofVirtual()
                          .start(
                              () -> {
                                try {
                                  Integer first = call.read();
                                  responseObserver.onNext(first);
                                  responseObserver.onCompleted();
                                } catch (StatusException e) {
                                  responseObserver.onError(e);
                                }
                              });
                      // Count what grpc actually pushes into the call, so a regression in the
                      // request(1) accounting shows up as over-delivery rather than as whatever
                      // the call happens to do with the surplus.
                      return new StreamObserver<Integer>() {
                        @Override
                        public void onNext(Integer value) {
                          delivered.incrementAndGet();
                          call.onNext(value);
                        }

                        @Override
                        public void onError(Throwable t) {
                          call.onError(t);
                        }

                        @Override
                        public void onCompleted() {
                          call.onCompleted();
                        }
                      };
                    }))
            .build();

    Server server = InProcessServerBuilder.forName(name).addService(service).build().start();
    ManagedChannel channel = InProcessChannelBuilder.forName(name).build();
    try {
      ClientCall<Integer, Integer> clientCall = channel.newCall(METHOD, CallOptions.DEFAULT);
      CountDownLatch done = new CountDownLatch(1);
      clientCall.start(
          new ClientCall.Listener<Integer>() {
            @Override
            public void onClose(Status status, Metadata trailers) {
              done.countDown();
            }
          },
          new Metadata());
      clientCall.request(1);
      clientCall.sendMessage(1);
      clientCall.sendMessage(2);
      clientCall.sendMessage(3);
      clientCall.halfClose();

      assertTrue(done.await(5, TimeUnit.SECONDS), "RPC should complete normally");

      Thread.sleep(500); // give the transport a moment to attempt delivering buffered messages

      // The constructor requests one message and read() requests one more after consuming it;
      // the handler never reads again, so the third message must never be delivered.
      assertTrue(
          delivered.get() <= 2,
          "delivered " + delivered.get() + " messages but only 2 were ever requested");
    } finally {
      channel.shutdownNow();
      server.shutdownNow();
    }
  }
}
