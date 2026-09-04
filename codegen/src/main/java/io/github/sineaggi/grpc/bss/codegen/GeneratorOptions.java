package io.github.sineaggi.grpc.bss.codegen;

import java.util.Arrays;
import java.util.Locale;

/**
 * Options passed to the plugin through protoc's {@code --grpcbss_opt=...} (or protobuf-gradle-plugin's
 * {@code option("...")}), which protoc delivers as a comma-separated {@code key=value} list in
 * {@code CodeGeneratorRequest.parameter}.
 */
public final class GeneratorOptions {

  /** Which nullness annotations to emit on generated classes. */
  public enum Nullness {
    /** {@code @org.jspecify.annotations.NullMarked} on each generated top-level class. */
    JSPECIFY,
    NONE
  }

  /** Which "generated code" marker annotation to emit on generated classes. */
  public enum Generated {
    /** {@code @io.grpc.stub.annotations.GrpcGenerated}, already on every consumer's classpath via grpc-stub. */
    GRPC,
    /** {@code @com.google.protobuf.Generated}, from protobuf-java. */
    PROTOBUF,
    NONE
  }

  private static final GeneratorOptions DEFAULTS =
      new GeneratorOptions(Nullness.JSPECIFY, Generated.GRPC);

  private final Nullness nullness;
  private final Generated generated;

  private GeneratorOptions(Nullness nullness, Generated generated) {
    this.nullness = nullness;
    this.generated = generated;
  }

  public static GeneratorOptions defaults() {
    return DEFAULTS;
  }

  public Nullness nullness() {
    return nullness;
  }

  public Generated generated() {
    return generated;
  }

  public static GeneratorOptions parse(String parameter) {
    Nullness nullness = DEFAULTS.nullness;
    Generated generated = DEFAULTS.generated;
    if (parameter.isEmpty()) {
      return DEFAULTS;
    }
    for (String option : parameter.split(",")) {
      int eq = option.indexOf('=');
      if (eq < 0) {
        throw new IllegalArgumentException(
            "Malformed option \"" + option + "\": expected key=value");
      }
      String key = option.substring(0, eq).trim();
      String value = option.substring(eq + 1).trim();
      switch (key) {
        case "nullness":
          nullness = enumValue(Nullness.class, key, value);
          break;
        case "generated":
          generated = enumValue(Generated.class, key, value);
          break;
        default:
          throw new IllegalArgumentException(
              "Unknown option \"" + key + "\"; accepted options: nullness, generated");
      }
    }
    return new GeneratorOptions(nullness, generated);
  }

  private static <E extends Enum<E>> E enumValue(Class<E> type, String key, String value) {
    try {
      return Enum.valueOf(type, value.toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(
          "Unknown value \""
              + value
              + "\" for option \""
              + key
              + "\"; accepted values: "
              + String.join(
                  ", ",
                  Arrays.stream(type.getEnumConstants())
                      .map(c -> c.name().toLowerCase(Locale.ROOT))
                      .toArray(String[]::new)));
    }
  }
}
