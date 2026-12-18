package eu.vnagy.hubstitute.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;

/** Starts the real application on a random port and talks to it over HTTP. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class HealthTest {

  private final HttpClient http = HttpClient.newHttpClient();

  @LocalServerPort int port;

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/_hubstitute/health",
        "/_hubstitute/health/liveness",
        "/_hubstitute/health/readiness"
      })
  void healthEndpointsReportUp(String path) throws IOException, InterruptedException {
    HttpResponse<String> response = get(path);

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("\"status\":\"UP\"");
  }

  @Test
  void actuatorIsNotExposedUnderItsDefaultPath() throws IOException, InterruptedException {
    // /actuator/... would clash with the git URL of a repository named "health", owned by a user
    // named "actuator". Management endpoints live under /_hubstitute (DESIGN.md §9).
    assertThat(get("/actuator/health").statusCode()).isEqualTo(404);
  }

  private HttpResponse<String> get(String path) throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build();
    return http.send(request, HttpResponse.BodyHandlers.ofString());
  }
}
