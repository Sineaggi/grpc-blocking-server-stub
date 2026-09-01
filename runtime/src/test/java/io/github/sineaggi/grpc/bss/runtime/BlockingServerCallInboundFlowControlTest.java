package io.github.sineaggi.grpc.bss.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * Real-grpc regression test for the inbound flow-control thread leak fixed by switching
 * BlockingServerCall to disableAutoRequest() + request(1)-per-read. See
 * docs/superpowers/specs/2026-09-01-grpc-vt-runtime-flow-control-fix-design.md. The fake test
 * double used elsewhere in this package doesn't model transport-level auto flow control, so it
 * can't catch this class of bug -- this test uses a real in-process grpc-java server/channel.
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
  void handlerThatStopsReadingEarlyLeavesNoThreadStuckInPublish() throws Exception {
    String name = InProcessServerBuilder.generateName();

    // Mirrors the shape of real generated client-streaming bridge code: read exactly one
    // message, send a response, complete -- deliberately not draining everything the client
    // sends. This is ordinary, legal server behavior, not misuse.
    ServerServiceDefinition service =
        ServerServiceDefinition.builder("test")
            .addMethod(
                METHOD,
                ServerCalls.asyncClientStreamingCall(
                    responseObserver -> {
                      BlockingServerCall<Integer, Integer> call =
                          new BlockingServerCall<>(responseObserver);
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
                      return call;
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

      assertFalse(
          anyThreadStuckInPublish(),
          "no thread should be parked in BlockingServerCall.publish()");
    } finally {
      channel.shutdownNow();
      server.shutdownNow();
    }
  }

  private static boolean anyThreadStuckInPublish() {
    for (Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet()) {
      for (StackTraceElement frame : entry.getValue()) {
        if (frame.getClassName().equals(BlockingServerCall.class.getName())
            && frame.getMethodName().equals("publish")) {
          return true;
        }
      }
    }
    return false;
  }
}
