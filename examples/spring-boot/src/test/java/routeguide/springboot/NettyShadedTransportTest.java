package routeguide.springboot;

/** {@link TransportIntegrationTest} over grpc-netty-shaded. */
class NettyShadedTransportTest extends TransportIntegrationTest {

  @Override
  protected Transport transport() {
    return Transport.NETTY_SHADED;
  }
}
