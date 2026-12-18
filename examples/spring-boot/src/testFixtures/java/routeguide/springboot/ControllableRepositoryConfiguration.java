package routeguide.springboot;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Replaces the application's repository with a {@link ControllableFeatureRepository}. Not a
 * {@code @Configuration}, so component scanning never picks it up; tests pass it as a source.
 */
public class ControllableRepositoryConfiguration {

  @Bean
  @Primary
  ControllableFeatureRepository controllableFeatureRepository() {
    return new ControllableFeatureRepository();
  }
}
