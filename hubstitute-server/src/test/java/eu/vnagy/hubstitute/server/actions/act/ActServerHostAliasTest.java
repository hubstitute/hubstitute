package eu.vnagy.hubstitute.server.actions.act;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Jobs reach hubstitute at {@code server-host-alias} with git, at the external URL's port, though
 * nothing listens there on {@code 127.0.0.1} (DESIGN.md §8, "The server's host name in jobs").
 */
@EnabledIf(value = ActTest.ENABLED, disabledReason = "the executor-act suite's")
class ActServerHostAliasTest extends ServerHostAliasTestSupport {

  private static final ServicePort SERVICE = new ServicePort("127.0.0.2");

  @DynamicPropertySource
  static void externalUrl(DynamicPropertyRegistry registry) {
    registry.add("hubstitute.test.external-url", SERVICE::url);
  }

  @BeforeEach
  void forward() {
    SERVICE.forwardTo(URI.create(baseUrl()).getPort());
  }

  @Test
  void gitFetchesARefThroughTheAliasAtTheExternalUrlsPort() throws Exception {
    String log = fetchedThroughTheAlias();

    assertThat(log).contains("server: http://hubstitute.localhost:" + SERVICE.port() + "\n");
  }
}
