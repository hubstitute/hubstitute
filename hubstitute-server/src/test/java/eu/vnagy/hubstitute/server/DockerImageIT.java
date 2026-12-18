package eu.vnagy.hubstitute.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Builds the Docker image from the Dockerfile and the packaged jar, exactly as a user would, and
 * checks that it starts and reports healthy.
 */
@Testcontainers
class DockerImageIT {

  private static final Path JAR = Path.of(System.getProperty("hubstitute.server.jar"));
  private static final Path DOCKERFILE =
      Path.of(System.getProperty("hubstitute.server.dockerfile"));

  @Container
  private static final GenericContainer<?> HUBSTITUTE =
      new GenericContainer<>(
              new ImageFromDockerfile("hubstitute-server-it", true)
                  .withFileFromPath("Dockerfile", DOCKERFILE)
                  .withFileFromPath("target/" + JAR.getFileName(), JAR))
          .withExposedPorts(8080)
          .waitingFor(Wait.forHttp("/_hubstitute/health/readiness").forStatusCode(200));

  @Test
  void imageStartsAndReportsHealthy() throws IOException, InterruptedException {
    URI health =
        URI.create(
            "http://"
                + HUBSTITUTE.getHost()
                + ":"
                + HUBSTITUTE.getMappedPort(8080)
                + "/_hubstitute/health");

    HttpResponse<String> response =
        HttpClient.newHttpClient()
            .send(HttpRequest.newBuilder(health).build(), HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("\"status\":\"UP\"");
  }

  @Test
  void imageRunsAsANonRootUser() throws IOException, InterruptedException {
    ExecResult id = HUBSTITUTE.execInContainer("id", "-u");

    assertThat(id.getStdout().strip()).isEqualTo("10001");
  }
}
