package io.github.sineaggi.grpc.bss.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

class NotOverriddenExceptionTest {

  @Test
  void instance_isSingleton() {
    assertSame(NotOverriddenException.INSTANCE, NotOverriddenException.INSTANCE);
  }

  @Test
  void instance_hasNoStackTrace() {
    assertEquals(0, NotOverriddenException.INSTANCE.getStackTrace().length);
  }
}
