package io.github.sineaggi.grpc.bss.codegen;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Options passed to the plugin through protoc's {@code --grpcbss_opt=...} (or
 * protobuf-gradle-plugin's {@code option("...")}), which protoc delivers as a comma-separated
 * {@code key=value} list in {@code CodeGeneratorRequest.parameter}.
 */
public final class GeneratorOptions {

  /** Which nullness annotations to emit on generated classes. */
  public enum Nullness {
    /** {@code @org.jspecify.annotations.NullMarked} on each generated top-level class. */
    JSPECIFY,
    NONE
  }

  /**
   * Which "generated code" marker annotation to emit on generated classes (the outer wrapper and
   * the nested ImplBase alike, since coverage tools inspect each class file on its own).
   */
  public enum GeneratedMarker {
    /**
     * {@code @io.grpc.stub.annotations.GrpcGenerated}: on every consumer's classpath via grpc-stub,
     * class-file retention, so bytecode tools such as JaCoCo see it.
     */
    GRPC,
    /**
     * {@code @com.google.protobuf.Generated}, from protobuf-java. Source retention only: it never
     * reaches a class file, so it helps javac-level tooling and nothing else.
     */
    PROTOBUF,
    NONE
  }

  private static final String KEY_NULLNESS = "nullness";
  private static final String KEY_GENERATED = "generated";
  private static final List<String> KEYS = Arrays.asList(KEY_NULLNESS, KEY_GENERATED);

  private static final GeneratorOptions DEFAULTS =
      new GeneratorOptions(Nullness.JSPECIFY, GeneratedMarker.GRPC);

  private final Nullness nullness;
  private final GeneratedMarker generated;

  private GeneratorOptions(Nullness nullness, GeneratedMarker generated) {
    this.nullness = nullness;
    this.generated = generated;
  }

  public static GeneratorOptions defaults() {
    return DEFAULTS;
  }

  public Nullness nullness() {
    return nullness;
  }

  public GeneratedMarker generated() {
    return generated;
  }

  /**
   * Parses the comma-separated {@code key=value} list. Blank entries (stray commas, surrounding
   * whitespace) are ignored; keys and values are case-sensitive and lowercase; a repeated key takes
   * its last value.
   */
  public static GeneratorOptions parse(String parameter) {
    Nullness nullness = DEFAULTS.nullness;
    GeneratedMarker generated = DEFAULTS.generated;
    for (String raw : parameter.split(",", -1)) {
      String option = raw.trim();
      if (option.isEmpty()) {
        continue;
      }
      int eq = option.indexOf('=');
      if (eq < 0) {
        throw new IllegalArgumentException(
            "Malformed option \"" + option + "\": expected key=value");
      }
      String key = option.substring(0, eq).trim();
      String value = option.substring(eq + 1).trim();
      switch (key) {
        case KEY_NULLNESS:
          nullness = enumValue(Nullness.class, key, value);
          break;
        case KEY_GENERATED:
          generated = enumValue(GeneratedMarker.class, key, value);
          break;
        default:
          throw new IllegalArgumentException(
              "Unknown option \"" + key + "\"; accepted options: " + String.join(", ", KEYS));
      }
    }
    return new GeneratorOptions(nullness, generated);
  }

  private static <E extends Enum<E>> E enumValue(Class<E> type, String key, String value) {
    for (E constant : type.getEnumConstants()) {
      if (name(constant).equals(value)) {
        return constant;
      }
    }
    throw new IllegalArgumentException(
        "Unknown value \""
            + value
            + "\" for option \""
            + key
            + "\"; accepted values: "
            + Arrays.stream(type.getEnumConstants())
                .map(GeneratorOptions::name)
                .collect(Collectors.joining(", ")));
  }

  /** The on-the-wire spelling of an enum constant: its name, lowercased. */
  private static String name(Enum<?> constant) {
    return constant.name().toLowerCase(Locale.ROOT);
  }
}
