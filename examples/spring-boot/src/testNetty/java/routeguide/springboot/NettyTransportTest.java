package routeguide.springboot;

/** {@link TransportIntegrationTest} over grpc-netty. */
class NettyTransportTest extends TransportIntegrationTest {

  @Override
  protected Transport transport() {
    return Transport.NETTY;
  }
}
