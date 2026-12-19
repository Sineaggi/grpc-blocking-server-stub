package routeguide;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

/**
 * The example runs the plugin with no options, so this pins the defaults as a consumer sees them:
 * both annotation classes resolve on the compile classpath purely through the runtime module's
 * dependencies (jspecify via api(), GrpcGenerated via grpc-stub).
 */
class GeneratedAnnotationsTest {

  @Test
  void generatedServiceClassIsNullMarked() {
    // @NullMarked has runtime retention: Kotlin and NullAway read it from bytecode, and reflection
    // sees it too.
    assertNotNull(RouteGuideBlockingGrpc.class.getAnnotation(NullMarked.class));
  }

  @Test
  void generatedServiceClassIsMarkedGrpcGenerated() throws IOException {
    // @GrpcGenerated has class-file retention (invisible to reflection), which is all the tools
    // that care about it -- javac, coverage exclusions -- need. So look at the class file itself.
    assertMarkedGrpcGenerated(RouteGuideBlockingGrpc.class);
  }

  @Test
  void generatedImplBaseIsMarkedGrpcGeneratedToo() throws IOException {
    // The nested ImplBase is where the generated method bodies live, and it is its own class
    // file; JaCoCo only consults the annotations of the class it is analysing.
    assertMarkedGrpcGenerated(RouteGuideBlockingGrpc.RouteGuideBlockingImplBase.class);
  }

  @Test
  void generatedBlockingServiceInterfaceIsMarkedGrpcGeneratedToo() throws IOException {
    // Its default methods are generated bodies in their own class file, so without the marker
    // they would show up in a consumer's coverage report.
    assertMarkedGrpcGenerated(RouteGuideBlockingGrpc.BlockingService.class);
  }

  private static void assertMarkedGrpcGenerated(Class<?> c) throws IOException {
    String classFile = new String(classBytes(c), StandardCharsets.ISO_8859_1);
    assertTrue(
        classFile.contains("Lio/grpc/stub/annotations/GrpcGenerated;"),
        "GrpcGenerated annotation descriptor missing from " + c.getName());
  }

  private static byte[] classBytes(Class<?> c) throws IOException {
    String resource = c.getName().replace('.', '/') + ".class";
    try (InputStream in = c.getClassLoader().getResourceAsStream(resource)) {
      assertNotNull(in, resource);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buf = new byte[8192];
      int n;
      while ((n = in.read(buf)) != -1) {
        out.write(buf, 0, n);
      }
      return out.toByteArray();
    }
  }
}
