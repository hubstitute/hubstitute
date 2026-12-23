package eu.vnagy.hubstitute.server.actions.act;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.StandardProtocolFamily;
import java.net.URI;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;

/**
 * The container runtime listens on a loopback TCP address, as the Docker-in-Docker sidecar in the
 * Kubernetes pod does: its host network is the executor's, so jobs reach {@code server-host-alias}
 * on loopback with git, through the forwarder to the external URL, which nothing answers for on
 * {@code 127.0.0.1}. Here the runtime's local socket is served on a loopback port.
 */
@EnabledIf(value = ActTest.ENABLED, disabledReason = "the executor-act suite's")
class ActDaemonOverTcpTest extends ServerHostAliasTestSupport {

  private static final ServicePort SERVICE = new ServicePort("127.0.0.2");

  @DynamicPropertySource
  static void daemonAndExternalUrl(DynamicPropertyRegistry registry) {
    registry.add("hubstitute.test.external-url", SERVICE::url);
    registry.add("hubstitute.test.docker-host", ActDaemonOverTcpTest::daemonOnLoopback);
  }

  @BeforeEach
  void forward() {
    SERVICE.forwardTo(URI.create(baseUrl()).getPort());
  }

  @Test
  void jobsOfADaemonOnLoopbackReachTheAliasOnLoopback() throws Exception {
    String log = fetchedThroughTheAlias();

    // At the external URL's port if the forwarder can listen there; on a busy loopback, another.
    assertThat(log).contains("server: http://hubstitute.localhost:");
  }

  /** Serves the container runtime's local socket at {@code tcp://127.0.0.1:<port>}. */
  private static String daemonOnLoopback() {
    URI daemon = DockerClientFactory.instance().getTransportConfig().getDockerHost();
    assertThat(daemon.getScheme()).as("the container runtime's socket").isEqualTo("unix");
    UnixDomainSocketAddress socket = UnixDomainSocketAddress.of(daemon.getPath());
    try {
      ServerSocket server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
      Thread.ofVirtual()
          .start(() -> {
            while (true) {
              try {
                Socket client = server.accept();
                Thread.ofVirtual().start(() -> forward(client, socket));
              } catch (IOException e) {
                return;
              }
            }
          });
      return "tcp://127.0.0.1:" + server.getLocalPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void forward(Socket client, UnixDomainSocketAddress socket) {
    try (client;
        SocketChannel upstream = SocketChannel.open(StandardProtocolFamily.UNIX)) {
      upstream.connect(socket);
      Thread back =
          Thread.ofVirtual()
              .start(() -> {
                try {
                  Channels.newInputStream(upstream).transferTo(client.getOutputStream());
                  client.shutdownOutput();
                } catch (IOException e) {
                  // Closed: the other direction ends too.
                }
              });
      client.getInputStream().transferTo(Channels.newOutputStream(upstream));
      upstream.shutdownOutput();
      back.join();
    } catch (IOException e) {
      // The client sees the connection closed.
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
