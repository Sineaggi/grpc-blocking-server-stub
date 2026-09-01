package io.github.sineaggi.grpc.bss.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.grpc.Status;
import io.grpc.StatusException;
import java.util.List;
import org.junit.jupiter.api.Test;

class BlockingResponseWriterTest {

  @Test
  void write_returnsTrueAndDelegatesOnHappyPath() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    BlockingResponseWriter<String> writer = new BlockingResponseWriter<>(resp);
    assertTrue(writer.write("reply1"));
    assertEquals(List.of("reply1"), resp.values);
  }

  @Test
  void write_returnsFalseWithoutCallingOnNextWhenCancelled() throws Exception {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    resp.cancelled = true;
    BlockingResponseWriter<String> writer = new BlockingResponseWriter<>(resp);
    assertFalse(writer.write("reply1"));
    assertTrue(resp.values.isEmpty());
  }

  @Test
  void write_throwsCheckedStatusExceptionWhenOnNextThrows() {
    FakeServerCallStreamObserver<String> resp = new FakeServerCallStreamObserver<>();
    resp.throwOnNextException = Status.CANCELLED.asRuntimeException();
    BlockingResponseWriter<String> writer = new BlockingResponseWriter<>(resp);

    StatusException e = assertThrows(StatusException.class, () -> writer.write("reply1"));
    assertEquals(Status.Code.CANCELLED, e.getStatus().getCode());
  }
}
