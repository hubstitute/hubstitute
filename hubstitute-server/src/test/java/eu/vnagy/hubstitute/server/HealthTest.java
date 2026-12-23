package eu.vnagy.hubstitute.server;

import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HealthTest extends IntegrationTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/_hubstitute/health",
        "/_hubstitute/health/liveness",
        "/_hubstitute/health/readiness"
      })
  void healthEndpointsReportUpWithoutAuthentication(String path) {
    Api.Response response = api().get(path);

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.json().get("status").asString()).isEqualTo("UP");
  }

  @Test
  void actuatorIsNotExposedUnderItsDefaultPath() {
    // /actuator/... would clash with the URLs of a repository named "health", owned by a user
    // named "actuator". Management endpoints live under /_hubstitute: this is the repository's
    // web page.
    Api.Response response = api().get("/actuator/health");
    assertThat(response.status()).isEqualTo(302);
    assertThat(response.header("Location"))
        .isEqualTo(baseUrl() + "/_hubstitute/ui/repos/actuator/health");
  }
}
