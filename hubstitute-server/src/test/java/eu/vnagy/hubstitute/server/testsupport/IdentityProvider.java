package eu.vnagy.hubstitute.server.testsupport;

import com.nimbusds.jwt.SignedJWT;
import java.util.List;
import java.util.Map;
import java.util.Set;
import no.nav.security.mock.oauth2.MockOAuth2Server;
import no.nav.security.mock.oauth2.OAuth2Config;
import no.nav.security.mock.oauth2.http.NettyWrapper;
import no.nav.security.mock.oauth2.token.DefaultOAuth2TokenCallback;
import no.nav.security.mock.oauth2.token.OAuth2TokenProvider;

/**
 * A real OIDC provider for the whole test JVM: navikt/mock-oauth2-server, run in-process. It
 * publishes discovery documents and signing keys over HTTP and issues real signed JWTs, so
 * hubstitute validates tokens exactly as in production.
 */
public final class IdentityProvider {

  /** The issuer hubstitute is configured with in tests. */
  public static final String ISSUER_ID = "hubstitute-test";

  private static final MockOAuth2Server SERVER = start();

  private IdentityProvider() {}

  private static MockOAuth2Server start() {
    // The Netty server: the MockWebServer one is excluded from the classpath (see pom.xml).
    OAuth2Config config =
        new OAuth2Config(
            false, null, null, false, new OAuth2TokenProvider(), Set.of(), new NettyWrapper(null));
    MockOAuth2Server server = new MockOAuth2Server(config);
    server.start();
    return server;
  }

  public static String issuerUrl() {
    return issuerUrl(ISSUER_ID);
  }

  public static String issuerUrl(String issuerId) {
    return SERVER.issuerUrl(issuerId).toString();
  }

  public static String jwksUrl() {
    return SERVER.jwksUrl(ISSUER_ID).toString();
  }

  public static int port() {
    return SERVER.issuerUrl(ISSUER_ID).port();
  }

  static SignedJWT issue(
      String issuerId, String subject, Map<String, Object> claims, long expirySeconds) {
    return SERVER.issueToken(
        issuerId,
        "hubstitute-tests",
        new DefaultOAuth2TokenCallback(
            issuerId, subject, "JWT", List.of("hubstitute"), claims, expirySeconds));
  }
}
