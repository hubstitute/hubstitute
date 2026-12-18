package eu.vnagy.hubstitute.server.tokens;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.Api.token;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHAuthorization;
import tools.jackson.databind.JsonNode;

/** {@code POST /authorizations}, and authentication with hubstitute tokens (DESIGN.md §5). */
class AuthorizationsTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token user;

  @BeforeEach
  void setUp() {
    bootstrap = new Bootstrap(api());
    user = bootstrap.loggedInUser("alice");
  }

  private String login() {
    return api().get("/user", user).json().get("login").asString();
  }

  @Test
  void aRealClientCreatesATokenAndUsesIt() throws IOException {
    GHAuthorization authorization =
        github(user.serialize()).createToken(List.of("repo", "read:org"), "ci", null);

    assertThat(authorization.getToken()).startsWith("gho_").hasSize(40);
    assertThat(authorization.getScopes()).containsExactly("repo", "read:org");
    assertThat(githubWithOAuthToken(authorization.getToken()).getMyself().getLogin())
        .isEqualTo(login());
  }

  @Test
  void theAuthorizationRepresentation() throws NoSuchAlgorithmException {
    Api.Response response =
        api()
            .post(
                "/authorizations",
                json(
                    "scopes", List.of("repo"),
                    "note", "deploy bot",
                    "note_url", "https://example.com/deploy",
                    "fingerprint", "laptop"),
                bearer(user));

    assertThat(response.status()).isEqualTo(201);
    JsonNode authorization = response.json();
    String secret = authorization.get("token").asString();
    assertThat(authorization.get("url").asString())
        .isEqualTo(baseUrl() + "/authorizations/" + authorization.get("id").asLong());
    assertThat(authorization.get("token_last_eight").asString())
        .isEqualTo(secret.substring(secret.length() - 8));
    assertThat(authorization.get("hashed_token").asString())
        .isEqualTo(
            HexFormat.of()
                .formatHex(
                    MessageDigest.getInstance("SHA-256")
                        .digest(secret.getBytes(StandardCharsets.UTF_8))));
    assertThat(authorization.get("note").asString()).isEqualTo("deploy bot");
    assertThat(authorization.get("note_url").asString()).isEqualTo("https://example.com/deploy");
    assertThat(authorization.get("fingerprint").asString()).isEqualTo("laptop");
    assertThat(authorization.get("app").get("name").asString()).isEqualTo("deploy bot");
    assertThat(authorization.get("app").get("client_id").asString())
        .isEqualTo("00000000000000000000");
    assertThat(authorization.get("user").get("login").asString()).isEqualTo(login());
    assertThat(authorization.get("expires_at").isNull()).isTrue();
  }

  @Test
  void withoutABodyTheTokenHasNoScopes() {
    Api.Response response = api().post("/authorizations", null, bearer(user));

    assertThat(response.status()).isEqualTo(201);
    assertThat(response.json().get("scopes")).isEmpty();
    assertThat(response.json().get("app").get("name").asString()).isEqualTo("hubstitute");
    String secret = response.json().get("token").asString();
    assertThat(api().get("/user", token(secret)).header("X-OAuth-Scopes")).isEmpty();
  }

  /** Scopes are stored and echoed as GitHub does, but not enforced (DESIGN.md §5). */
  @Test
  void responsesToTokenRequestsCarryTheTokensScopes() {
    String secret = createToken(json("scopes", List.of("repo", "admin:org")));

    Api.Response response = api().get("/user", token(secret));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.header("X-OAuth-Scopes")).isEqualTo("repo, admin:org");
    assertThat(api().get("/user", user).header("X-OAuth-Scopes")).isNull();
  }

  @Test
  void bothSchemesWorkWithTokens() {
    String secret = createToken(null);

    assertThat(api().get("/user", "Authorization", "Bearer " + secret).status()).isEqualTo(200);
    assertThat(api().get("/user", "Authorization", "token " + secret).status()).isEqualTo(200);
  }

  @Test
  void aTokenCanCreateAnotherToken() {
    String secret = createToken(null);

    assertThat(api().post("/authorizations", null, token(secret)).status()).isEqualTo(201);
  }

  @Test
  void unknownTokensAreBadCredentials() {
    for (String secret : List.of("gho_" + "x".repeat(36), "ghp_unknown", "github_pat_unknown")) {
      assertGitHubError(api().get("/user", token(secret)), 401, "Bad credentials");
    }
  }

  @Test
  void creatingATokenNeedsACaller() {
    assertGitHubError(api().post("/authorizations", null), 401, "Requires authentication");
  }

  @Test
  void invalidDescriptionsAreValidationErrors() {
    for (String body :
        List.of(
            json("scopes", List.of("not a scope")),
            json("scopes", List.of("x".repeat(101))),
            json("scopes", java.util.Collections.nCopies(41, "x".repeat(100))),
            json("scopes", java.util.Arrays.asList("repo", null)))) {
      assertValidationFailed(
          api().post("/authorizations", body, bearer(user)), "OauthAccess", "scopes", "invalid");
    }
    assertValidationFailed(
        api().post("/authorizations", json("note_url", "not/absolute"), bearer(user)),
        "OauthAccess",
        "note_url",
        "invalid");
    assertValidationFailed(
        api().post("/authorizations", json("note_url", "https://bad url"), bearer(user)),
        "OauthAccess",
        "note_url",
        "invalid");
    assertValidationFailed(
        api().post("/authorizations", json("note", "x".repeat(1025)), bearer(user)),
        "OauthAccess",
        "note",
        "invalid");
  }

  /** The admin flag is the one the account's last JWT set. */
  @Test
  void aSiteAdminsTokenIsASiteAdminsToken() {
    String secret = createToken(bootstrap.admin(), null);

    assertThat(api().get("/user", token(secret)).json().get("site_admin").asBoolean()).isTrue();
    assertThat(api().get("/_hubstitute/no-such-endpoint", token(secret)).status()).isEqualTo(404);
  }

  private String createToken(String body) {
    return createToken(user, body);
  }

  private String createToken(Token owner, String body) {
    Api.Response response = api().post("/authorizations", body, bearer(owner));
    assertThat(response.status()).as(response.body()).isEqualTo(201);
    return response.json().get("token").asString();
  }
}
