package routeguide.springboot;

import io.grpc.Status;
import java.util.concurrent.Executor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.grpc.server.exception.GrpcExceptionHandler;

/**
 * A Spring Boot application serving {@link RouteGuideService} through Spring gRPC.
 *
 * <p>The service runs its RPC bodies on Boot's own {@code applicationTaskExecutor}. With {@code
 * spring.threads.virtual.enabled=true} (see {@code application.properties}) that executor starts a
 * virtual thread per task, and Boot also manages its shutdown: {@code
 * spring.task.execution.shutdown.await-termination-period} bounds how long a handler that ignores
 * cancellation can hold up the application's shutdown before it's interrupted. An {@code
 * ExecutorService} declared as a bean of its own would instead be closed by Spring with {@code
 * close()}, which waits for every running handler with no time limit.
 */
@SpringBootApplication
public class RouteGuideApplication {

  public static void main(String[] args) {
    SpringApplication.run(RouteGuideApplication.class, args);
  }

  @Bean
  FeatureRepository featureRepository() {
    return new InMemoryFeatureRepository();
  }

  @Bean
  RouteGuideService routeGuideService(
      @Qualifier("applicationTaskExecutor") Executor executor, FeatureRepository features) {
    return new RouteGuideService(executor, features);
  }

  @Bean
  GrpcExceptionHandler invalidArgumentHandler() {
    return e ->
        e instanceof IllegalArgumentException
            ? Status.INVALID_ARGUMENT.withDescription(e.getMessage()).asException()
            : null;
  }
}
