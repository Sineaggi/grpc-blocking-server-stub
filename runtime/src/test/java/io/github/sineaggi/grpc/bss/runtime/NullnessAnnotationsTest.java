package io.github.sineaggi.grpc.bss.runtime;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Method;
import java.util.Arrays;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * The runtime is the half of the null-safety story the generator can't switch on or off: generated
 * code refers to these types, so Kotlin and Java nullness checkers need them marked too.
 */
class NullnessAnnotationsTest {

  @Test
  void everyPublicRuntimeClassIsNullMarked() {
    for (Class<?> c :
        Arrays.asList(
            BlockingCallDispatcher.class,
            BlockingResponseWriter.class,
            BlockingServerCall.class,
            NotOverriddenException.class)) {
      assertNotNull(c.getAnnotation(NullMarked.class), c.getName() + " is not @NullMarked");
    }
  }

  @Test
  void blockingServerCallRead_returnsNullableAtEndOfStream() throws NoSuchMethodException {
    Method read = BlockingServerCall.class.getMethod("read");
    AnnotatedType returnType = read.getAnnotatedReturnType();

    assertTrue(
        returnType.isAnnotationPresent(Nullable.class),
        "read() returns null at end of stream, so its return type must be @Nullable");
  }
}
