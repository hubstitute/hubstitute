package eu.vnagy.hubstitute.server;

import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.IdentityProvider;
import eu.vnagy.hubstitute.server.testsupport.TestInfrastructure;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Builds the Docker image from the Dockerfile and the packaged jar, exactly as a user would, runs
 * it against PostgreSQL and an OIDC provider, and uses it.
 *
 * <p>The OIDC provider runs in this JVM. The container reaches it as {@code
 * host.testcontainers.internal}, while tokens name it {@code localhost}: exactly the situation
 * {@code hubstitute.auth.jwk-set-uri} is for.
 */
@Testcontainers
class DockerImageIT {

  private static final Path JAR = Path.of(System.getProperty("hubstitute.server.jar"));
  private static final Path DOCKERFILE =
      Path.of(System.getProperty("hubstitute.server.dockerfile"));

  private static final Network NETWORK = Network.newNetwork();

  static {
    org.testcontainers.Testcontainers.exposeHostPorts(IdentityProvider.port());
  }

  @Container
  private static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer(TestInfrastructure.POSTGRES_IMAGE)
          .withNetwork(NETWORK)
          .withNetworkAliases("postgres");

  @Container
  private static final GenericContainer<?> HUBSTITUTE =
      new GenericContainer<>(
              new ImageFromDockerfile("hubstitute-server-it", true)
                  .withFileFromPath("Dockerfile", DOCKERFILE)
                  .withFileFromPath("target/" + JAR.getFileName(), JAR))
          .withNetwork(NETWORK)
          .dependsOn(POSTGRES)
          .withEnv("SPRING_DATASOURCE_URL", "jdbc:postgresql://postgres:5432/test")
          .withEnv("SPRING_DATASOURCE_USERNAME", "test")
          .withEnv("SPRING_DATASOURCE_PASSWORD", "test")
          .withEnv("HUBSTITUTE_AUTH_ISSUER_URI", IdentityProvider.issuerUrl())
          .withEnv(
              "HUBSTITUTE_AUTH_JWK_SET_URI",
              IdentityProvider.jwksUrl().replace("localhost", "host.testcontainers.internal"))
          .withExposedPorts(8080)
          .waitingFor(Wait.forHttp("/_hubstitute/health/readiness").forStatusCode(200));

  private static Api api() {
    return new Api("http://" + HUBSTITUTE.getHost() + ":" + HUBSTITUTE.getMappedPort(8080));
  }

  @Test
  void imageStartsAndReportsHealthyIncludingTheDatabase() {
    Api.Response response = api().get("/_hubstitute/health");

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.json().get("status").asString()).isEqualTo("UP");
  }

  @Test
  void aTokenOfTheConfiguredIssuerLogsIn() {
    Api.Response response = api().get("/user", Token.forUser("alice"));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.json().get("login").asString()).isEqualTo("alice");
  }

  @Test
  void imageRunsAsANonRootUser() throws IOException, InterruptedException {
    ExecResult id = HUBSTITUTE.execInContainer("id", "-u");

    assertThat(id.getStdout().strip()).isEqualTo("10001");
  }
}
