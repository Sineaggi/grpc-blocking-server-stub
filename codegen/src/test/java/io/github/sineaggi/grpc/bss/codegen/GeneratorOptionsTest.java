package io.github.sineaggi.grpc.bss.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GeneratorOptionsTest {

  @Test
  void parse_emptyParameter_usesDefaults() {
    GeneratorOptions options = GeneratorOptions.parse("");

    assertEquals(GeneratorOptions.Nullness.JSPECIFY, options.nullness());
    assertEquals(GeneratorOptions.Generated.GRPC, options.generated());
  }

  @Test
  void parse_nullnessNone() {
    assertEquals(
        GeneratorOptions.Nullness.NONE, GeneratorOptions.parse("nullness=none").nullness());
  }

  @Test
  void parse_generatedProtobuf() {
    assertEquals(
        GeneratorOptions.Generated.PROTOBUF,
        GeneratorOptions.parse("generated=protobuf").generated());
  }

  @Test
  void parse_generatedNone() {
    assertEquals(
        GeneratorOptions.Generated.NONE, GeneratorOptions.parse("generated=none").generated());
  }

  @Test
  void parse_commaJoinedOptions_appliesBoth() {
    GeneratorOptions options = GeneratorOptions.parse("nullness=none,generated=protobuf");

    assertEquals(GeneratorOptions.Nullness.NONE, options.nullness());
    assertEquals(GeneratorOptions.Generated.PROTOBUF, options.generated());
  }

  @Test
  void parse_unknownKey_throwsNamingKeyAndAcceptedKeys() {
    IllegalArgumentException e =
        assertThrows(IllegalArgumentException.class, () -> GeneratorOptions.parse("nulness=none"));

    assertTrue(e.getMessage().contains("nulness"), e.getMessage());
    assertTrue(e.getMessage().contains("nullness"), e.getMessage());
    assertTrue(e.getMessage().contains("generated"), e.getMessage());
  }

  @Test
  void parse_unknownValue_throwsNamingValueAndAcceptedValues() {
    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class, () -> GeneratorOptions.parse("nullness=jsr305"));

    assertTrue(e.getMessage().contains("jsr305"), e.getMessage());
    assertTrue(e.getMessage().contains("jspecify"), e.getMessage());
    assertTrue(e.getMessage().contains("none"), e.getMessage());
  }

  @Test
  void parse_optionWithoutEquals_throws() {
    IllegalArgumentException e =
        assertThrows(IllegalArgumentException.class, () -> GeneratorOptions.parse("nullness"));

    assertTrue(e.getMessage().contains("nullness"), e.getMessage());
  }
}
