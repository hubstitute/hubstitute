package eu.vnagy.hubstitute.server.testsupport;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** What every integration test's application gets: a real PostgreSQL and response validation. */
@TestConfiguration(proxyBeanMethods = false)
public class TestInfrastructure {

  public static final String POSTGRES_IMAGE = "postgres:19-alpine";

  /** Docker-in-Docker, the job runtime in the image and Kubernetes tests (DESIGN.md §11). */
  public static final String DIND_IMAGE = "docker.io/library/docker:29.10.2-dind";

  @Bean
  @ServiceConnection
  PostgreSQLContainer postgres() {
    return new PostgreSQLContainer(POSTGRES_IMAGE);
  }

  /** Outermost, so that it sees every response, including those written by other filters. */
  @Bean
  FilterRegistrationBean<ResponseValidationFilter> responseValidationFilter() {
    FilterRegistrationBean<ResponseValidationFilter> registration =
        new FilterRegistrationBean<>(new ResponseValidationFilter());
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
    return registration;
  }
}
