package eu.vnagy.hubstitute.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import eu.vnagy.hubstitute.server.testsupport.TestInfrastructure;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Configuration mistakes that must stop hubstitute from starting. */
@Testcontainers
class StartupTest {

  @Container
  private static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer(TestInfrastructure.POSTGRES_IMAGE);

  @Test
  void anOidcIssuerIsMandatory() {
    SpringApplicationBuilder application =
        new SpringApplicationBuilder(HubstituteApplication.class)
            .properties(
                "server.port=0",
                "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "spring.datasource.username=" + POSTGRES.getUsername(),
                "spring.datasource.password=" + POSTGRES.getPassword());

    assertThatThrownBy(application::run)
        .satisfies(e ->
            assertThat(rootCause(e))
                .hasMessage(
                    "hubstitute.auth.issuer-uri must be set: an OIDC issuer is the only way"
                        + " users get in"));
  }

  private static Throwable rootCause(Throwable e) {
    Throwable cause = e;
    while (cause.getCause() != null) {
      cause = cause.getCause();
    }
    return cause;
  }
}
