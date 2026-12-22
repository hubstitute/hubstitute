package eu.vnagy.hubstitute.server.actions.act;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * As {@link ActServerHostAliasTest}, but something other than hubstitute listens on the external
 * URL's port at {@code 127.0.0.1}: jobs reach hubstitute at the alias on another port (DESIGN.md
 * §8, "The server's host name in jobs").
 */
@EnabledIf(value = ActTest.ENABLED, disabledReason = "the executor-act suite's")
class ActServerHostAliasPortTakenTest extends ServerHostAliasTestSupport {

  private static final ServicePort SERVICE = new ServicePort("127.0.0.2");

  /** Not hubstitute: it closes every connection. */
  private static final ServerSocket SQUATTER = squat(SERVICE.port());

  @DynamicPropertySource
  static void externalUrl(DynamicPropertyRegistry registry) {
    registry.add("hubstitute.test.external-url", SERVICE::url);
  }

  @BeforeEach
  void forward() {
    SERVICE.forwardTo(URI.create(baseUrl()).getPort());
  }

  @Test
  void gitFetchesARefThroughTheAliasAtAnotherPort() throws Exception {
    String log = fetchedThroughTheAlias();

    assertThat(log)
        .contains("server: http://hubstitute.localhost:")
        .doesNotContain("server: http://hubstitute.localhost:" + SERVICE.port() + "\n");
  }

  private static ServerSocket squat(int port) {
    try {
      ServerSocket socket = new ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"));
      Thread.ofVirtual()
          .start(() -> {
            while (true) {
              try (Socket connection = socket.accept()) {
                // Closed at once.
              } catch (IOException e) {
                return;
              }
            }
          });
      return socket;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
