package eu.vnagy.hubstitute.server;

import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.IdentityProvider;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Logins;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * {@code hubstitute.auth.jwk-set-uri}: signing keys from an explicit URL instead of the issuer's
 * discovery document, for when hubstitute reaches the issuer under another URL than clients do.
 */
class JwkSetUriTest extends IntegrationTest {

  @DynamicPropertySource
  static void jwkSetUri(DynamicPropertyRegistry registry) {
    registry.add("hubstitute.auth.jwk-set-uri", IdentityProvider::jwksUrl);
  }

  @Test
  void tokensAreValidatedWithTheConfiguredKeys() throws IOException {
    String login = Logins.unique("alice");

    assertThat(github(Token.forUser(login).serialize()).getMyself().getLogin()).isEqualTo(login);
  }

  @Test
  void theIssuerIsStillChecked() {
    Token token = Token.forUser(Logins.unique("bob")).fromIssuer("another-issuer");

    assertThat(api().get("/user", token).status()).isEqualTo(401);
  }
}
