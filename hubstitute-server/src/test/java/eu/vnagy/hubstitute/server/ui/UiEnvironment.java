package eu.vnagy.hubstitute.server.ui;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.Playwright;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.MountableFile;

/**
 * What the UI tests share, for the whole JVM: a Keycloak with the demo realm ({@code
 * deploy/keycloak}), and a Chromium in Playwright's image, both on one container network.
 *
 * <p>The browser sees hubstitute at {@code localhost}, as the test JVM does: its container forwards
 * the port to the host (through Testcontainers' {@code host.testcontainers.internal}). Logging in
 * needs Web Crypto (PKCE), which browsers only offer to secure origins, and localhost is one. It
 * sees Keycloak as {@code keycloak}, which is the issuer. hubstitute, in the test JVM, fetches
 * Keycloak's keys through the mapped port, as the compose quickstart does (DESIGN.md §5).
 */
final class UiEnvironment {

  static final String KEYCLOAK_IMAGE = "quay.io/keycloak/keycloak:26.8.3";

  /** The Java client's (pom.xml): the browser server must be the same version. */
  static final String PLAYWRIGHT_VERSION = System.getProperty("hubstitute.playwright-version");

  static final String REALM = "hubstitute";

  /** hubstitute's port: chosen first, since Keycloak's realm names the UI's address. */
  static final int PORT = freePort();

  private static final Network NETWORK = Network.newNetwork();

  @SuppressWarnings("resource")
  private static final GenericContainer<?> KEYCLOAK =
      new GenericContainer<>(KEYCLOAK_IMAGE)
          .withNetwork(NETWORK)
          .withNetworkAliases("keycloak")
          .withExposedPorts(8080)
          .withEnv(
              Map.of(
                  "KC_BOOTSTRAP_ADMIN_USERNAME", "admin",
                  "KC_BOOTSTRAP_ADMIN_PASSWORD", "admin",
                  // The issuer, however Keycloak is reached: the browser's name for it.
                  "KC_HOSTNAME", "http://keycloak:8080",
                  "HUBSTITUTE_URL", uiOrigin()))
          .withCopyFileToContainer(
              MountableFile.forHostPath(Path.of(System.getProperty("hubstitute.keycloak-realm"))),
              "/opt/keycloak/data/import/hubstitute-realm.json")
          .withCommand("start-dev", "--import-realm")
          .waitingFor(
              Wait.forHttp("/realms/" + REALM)
                  .forPort(8080)
                  .withStartupTimeout(Duration.ofMinutes(3)));

  @SuppressWarnings("resource")
  private static final GenericContainer<?> BROWSER_SERVER =
      new GenericContainer<>("mcr.microsoft.com/playwright:v" + PLAYWRIGHT_VERSION + "-noble")
          .withNetwork(NETWORK)
          .withExposedPorts(3000)
          .withSharedMemorySize(1024L * 1024 * 1024)
          .withCommand(
              "/bin/sh",
              "-c",
              "node -e \""
                  + forwarder()
                  + "\" & npx -y playwright@"
                  + PLAYWRIGHT_VERSION
                  + " run-server --port 3000 --host 0.0.0.0")
          .waitingFor(
              Wait.forLogMessage(".*Listening on.*", 1).withStartupTimeout(Duration.ofMinutes(5)));

  private static Browser browser;

  static {
    // Before the containers start: they get the host name of the forwarded port.
    Testcontainers.exposeHostPorts(PORT);
    Startables.deepStart(KEYCLOAK, BROWSER_SERVER).join();
  }

  private UiEnvironment() {}

  /** Where the browser, and the test JVM, reach hubstitute. */
  static String uiOrigin() {
    return "http://localhost:" + PORT;
  }

  /** A TCP forwarder, in Node: from the browser container's localhost to hubstitute. */
  private static String forwarder() {
    return ("const net = require('net');"
            + " net.createServer(c => {"
            + " const s = net.connect(PORT, 'host.testcontainers.internal');"
            + " c.pipe(s); s.pipe(c); c.on('error', () => s.destroy());"
            + " s.on('error', () => c.destroy()); })"
            + ".listen(PORT, '127.0.0.1');")
        .replace("PORT", String.valueOf(PORT));
  }

  /** The issuer, as the browser reaches it, and as tokens carry it. */
  static String issuer() {
    return "http://keycloak:8080/realms/" + REALM;
  }

  /** Keycloak, as the test JVM reaches it. */
  static String keycloakUrl() {
    return "http://" + KEYCLOAK.getHost() + ":" + KEYCLOAK.getMappedPort(8080);
  }

  static String jwkSetUri() {
    return keycloakUrl() + "/realms/" + REALM + "/protocol/openid-connect/certs";
  }

  /** One browser for all UI tests; each test gets its own context (cookies, storage). */
  static synchronized Browser browser() {
    if (browser == null) {
      // The browser runs in the container: this JVM needs only Playwright's driver.
      Playwright playwright =
          Playwright.create(
              new Playwright.CreateOptions()
                  .setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")));
      browser =
          playwright
              .chromium()
              .connect(
                  "ws://"
                      + BROWSER_SERVER.getHost()
                      + ":"
                      + BROWSER_SERVER.getMappedPort(3000)
                      + "/");
      Runtime.getRuntime()
          .addShutdownHook(
              new Thread(() -> {
                browser.close();
                playwright.close();
              }));
    }
    return browser;
  }

  private static int freePort() {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
