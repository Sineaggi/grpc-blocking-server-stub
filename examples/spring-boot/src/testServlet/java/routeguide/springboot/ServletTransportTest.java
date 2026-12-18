package routeguide.springboot;

/** {@link TransportIntegrationTest} over grpc-servlet-jakarta on Tomcat. */
class ServletTransportTest extends TransportIntegrationTest {

  @Override
  protected Transport transport() {
    return Transport.SERVLET;
  }
}
