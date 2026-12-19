package io.github.sineaggi.grpc.bss.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.grpc.CallOptions;
import io.grpc.ManagedChannel;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerServiceDefinition;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.BlockingClientCall;
import io.grpc.stub.ClientCalls;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The grpc-kotlin-shaped entry points, exercised through a real server for every RPC shape. */
class BlockingServerCallsEndToEndTest {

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

  private static MethodDescriptor<Integer, Integer> method(
      MethodDescriptor.MethodType type, String name) {
    return MethodDescriptor.<Integer, Integer>newBuilder()
        .setType(type)
        .setFullMethodName("test/" + name)
        .setRequestMarshaller(INT_MARSHALLER)
        .setResponseMarshaller(INT_MARSHALLER)
        .build();
  }

  private static final MethodDescriptor<Integer, Integer> UNARY =
      method(MethodDescriptor.MethodType.UNARY, "unary");
  private static final MethodDescriptor<Integer, Integer> SERVER_STREAMING =
      method(MethodDescriptor.MethodType.SERVER_STREAMING, "serverStreaming");
  private static final MethodDescriptor<Integer, Integer> CLIENT_STREAMING =
      method(MethodDescriptor.MethodType.CLIENT_STREAMING, "clientStreaming");
  private static final MethodDescriptor<Integer, Integer> BIDI =
      method(MethodDescriptor.MethodType.BIDI_STREAMING, "bidi");

  private Server server;
  private ManagedChannel channel;

  /**
   * grpc's own callback executor for the in-process server. JUnit closes it after
   * {@code @AfterEach} (or the test's own finally block) has shut the server down, so nothing is
   * queued on it by then.
   */
  @AutoClose
  private final ExecutorService serverExecutor = Executors.newVirtualThreadPerTaskExecutor();

  @BeforeEach
  void start() throws Exception {
    BlockingCallDispatcher dispatcher =
        new BlockingCallDispatcher(Executors.newVirtualThreadPerTaskExecutor());
    ServerServiceDefinition service =
        ServerServiceDefinition.builder("test")
            .addMethod(
                BlockingServerCalls.unaryServerMethodDefinition(
                    dispatcher, UNARY, request -> request + 1))
            .addMethod(
                BlockingServerCalls.serverStreamingServerMethodDefinition(
                    dispatcher,
                    SERVER_STREAMING,
                    (request, call) -> {
                      for (int i = 0; i < request; i++) {
                        call.write(i);
                      }
                    }))
            .addMethod(
                BlockingServerCalls.clientStreamingServerMethodDefinition(
                    dispatcher,
                    CLIENT_STREAMING,
                    call -> {
                      int sum = 0;
                      Integer next;
                      while ((next = call.read()) != null) {
                        sum += next;
                      }
                      return sum;
                    }))
            .addMethod(
                BlockingServerCalls.bidiStreamingServerMethodDefinition(
                    dispatcher,
                    BIDI,
                    call -> {
                      Integer next;
                      while ((next = call.read()) != null) {
                        call.write(next * 2);
                      }
                    }))
            .build();
    String name = InProcessServerBuilder.generateName();
    server =
        InProcessServerBuilder.forName(name)
            .executor(serverExecutor)
            .addService(service)
            .build()
            .start();
    channel = InProcessChannelBuilder.forName(name).build();
  }

  @AfterEach
  void stop() throws Exception {
    channel.shutdownNow();
    server.shutdownNow();
    server.awaitTermination(5, TimeUnit.SECONDS);
  }

  @Test
  void unary_roundTrips() {
    assertEquals(42, ClientCalls.blockingUnaryCall(channel, UNARY, CallOptions.DEFAULT, 41));
  }

  @Test
  void serverStreaming_streamsEveryWrite() {
    Iterator<Integer> responses =
        ClientCalls.blockingServerStreamingCall(channel, SERVER_STREAMING, CallOptions.DEFAULT, 3);
    List<Integer> collected = new ArrayList<>();
    responses.forEachRemaining(collected::add);
    assertEquals(List.of(0, 1, 2), collected);
  }

  @Test
  void clientStreaming_readsUntilHalfCloseThenAnswers() throws Exception {
    BlockingClientCall<Integer, Integer> call =
        ClientCalls.blockingClientStreamingCall(channel, CLIENT_STREAMING, CallOptions.DEFAULT);
    call.write(1);
    call.write(2);
    call.write(3);
    call.halfClose();
    assertEquals(6, call.read());
  }

  @Test
  void bidi_readsAndWritesOnTheSameHandle() throws Exception {
    BlockingClientCall<Integer, Integer> call =
        ClientCalls.blockingBidiStreamingCall(channel, BIDI, CallOptions.DEFAULT);
    call.write(5);
    assertEquals(10, call.read());
    call.halfClose();
    assertFalse(call.hasNext());
  }
}
