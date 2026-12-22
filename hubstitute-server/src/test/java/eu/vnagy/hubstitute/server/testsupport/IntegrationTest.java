package eu.vnagy.hubstitute.server.testsupport;

import eu.vnagy.hubstitute.server.HubstituteApplication;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.extension.ExtendWith;
import org.kohsuke.github.GitHub;
import org.kohsuke.github.GitHubBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base class of the integration suite (DESIGN.md §10): starts the real application against a real
 * PostgreSQL and a real OIDC provider. Tests talk to it only over HTTP.
 *
 * <p>The port is chosen before the application starts, so that {@code hubstitute.external-url} is
 * the address the application really listens on, and clients can follow the URLs it returns.
 */
@SpringBootTest(classes = HubstituteApplication.class, webEnvironment = WebEnvironment.DEFINED_PORT)
@Import(TestInfrastructure.class)
@ExtendWith(ResponseValidationExtension.class)
public abstract class IntegrationTest {

  @Autowired private WebServerApplicationContext context;

  @DynamicPropertySource
  static void hubstituteProperties(DynamicPropertyRegistry registry) {
    int port = freePort();
    registry.add("server.port", () -> port);
    // A test class can put something in front, with hubstitute.test.external-url.
    registry.add(
        "hubstitute.external-url",
        () -> "${hubstitute.test.external-url:http://localhost:" + port + "}");
    registry.add("hubstitute.auth.issuer-uri", IdentityProvider::issuerUrl);
    // Each application gets its own: its startup sweep deletes directories without a row.
    Path dataDir = temporaryDirectory();
    registry.add("hubstitute.data-dir", dataDir::toString);
  }

  /** Where the application keeps its bare git repositories. */
  protected Path repositoriesDirectory() {
    return Path.of(context.getEnvironment().getRequiredProperty("hubstitute.data-dir"))
        .resolve("repositories");
  }

  /** The base URL of the running application. */
  protected String baseUrl() {
    return "http://localhost:" + context.getWebServer().getPort();
  }

  protected Api api() {
    return new Api(baseUrl());
  }

  /** A real GitHub client, authenticated like a GitHub App would with a JWT (Bearer scheme). */
  protected GitHub github(String token) {
    try {
      return new GitHubBuilder().withEndpoint(baseUrl()).withJwtToken(token).build();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** A real GitHub client, authenticated like with a personal access token (token scheme). */
  protected GitHub githubWithOAuthToken(String token) {
    try {
      return new GitHubBuilder().withEndpoint(baseUrl()).withOAuthToken(token).build();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  protected GitHub anonymousGithub() {
    try {
      return new GitHubBuilder().withEndpoint(baseUrl()).build();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Path temporaryDirectory() {
    try {
      return Files.createTempDirectory("hubstitute-data-");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static int freePort() {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
