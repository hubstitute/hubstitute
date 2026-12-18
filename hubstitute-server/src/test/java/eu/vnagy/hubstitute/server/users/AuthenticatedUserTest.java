package eu.vnagy.hubstitute.server.users;

import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Logins;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHMyself;
import tools.jackson.databind.JsonNode;

/** {@code GET /user}, and with it the OIDC authentication and just-in-time users (DESIGN.md §5). */
class AuthenticatedUserTest extends IntegrationTest {

  @Test
  void aTokenCreatesItsUserOnFirstUse() throws IOException {
    String login = Logins.unique("alice");
    Token token = Token.forUser(login).claim("name", "Alice Example");

    GHMyself me = github(token.serialize()).getMyself();

    assertThat(me.getLogin()).isEqualTo(login);
    assertThat(me.getId()).isPositive();
    assertThat(me.getType()).isEqualTo("User");
    assertThat(me.isSiteAdmin()).isFalse();
    assertThat(me.getName()).isEqualTo("Alice Example");
    assertThat(me.getHtmlUrl()).hasToString(baseUrl() + "/" + login);
    assertThat(me.getUrl()).hasToString(baseUrl() + "/users/" + login);
  }

  @Test
  void laterTokensOfTheSameSubjectGetTheSameUser() throws IOException {
    String login = Logins.unique("bob");

    long first = github(Token.forUser(login).serialize()).getMyself().getId();
    long second = github(Token.forUser(login).serialize()).getMyself().getId();

    assertThat(second).isEqualTo(first);
  }

  @Test
  void theTokenSchemeOfPersonalAccessTokensIsAcceptedToo() throws IOException {
    String login = Logins.unique("carol");

    GHMyself me = githubWithOAuthToken(Token.forUser(login).serialize()).getMyself();

    assertThat(me.getLogin()).isEqualTo(login);
  }

  @Test
  void theFullRepresentationHasEveryPropertyGitHubReturns() {
    String login = Logins.unique("dave");

    Api.Response response =
        api().get("/user", Token.forUser(login).claim("email", login + "@example.com"));

    // The response is also validated against the OpenAPI description, like every response.
    assertThat(response.status()).isEqualTo(200);
    JsonNode user = response.json();
    assertThat(user.get("user_view_type").asString()).isEqualTo("private");
    assertThat(user.get("email").asString()).isEqualTo(login + "@example.com");
    assertThat(user.get("node_id").asString()).isNotBlank();
    assertThat(user.get("gravatar_id").asString()).isEmpty();
    assertThat(user.get("following_url").asString())
        .isEqualTo(baseUrl() + "/users/" + login + "/following{/other_user}");
    // Required by the description, even when null.
    assertThat(user.has("bio")).isTrue();
    assertThat(user.get("bio").isNull()).isTrue();
    // Optional and absent: left out, not null.
    assertThat(user.has("plan")).isFalse();
    // GitHub's timestamps: UTC, whole seconds.
    assertThat(user.get("created_at").asString())
        .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z");
  }

  @Test
  void theAdminRoleMakesASiteAdmin() throws IOException {
    String login = Logins.unique("erin");

    assertThat(github(Token.forUser(login).admin().serialize()).getMyself().isSiteAdmin()).isTrue();
  }

  @Test
  void losingTheAdminRoleIsPickedUpByTheNextRequest() throws IOException {
    String login = Logins.unique("frank");
    github(Token.forUser(login).admin().serialize()).getMyself();

    assertThat(github(Token.forUser(login).serialize()).getMyself().isSiteAdmin()).isFalse();
  }

  @Test
  void theAdminRoleMayBeASingleString() throws IOException {
    String login = Logins.unique("grace");
    Token token = Token.forUser(login).claim("realm_access", Map.of("roles", Token.ADMIN_ROLE));

    assertThat(github(token.serialize()).getMyself().isSiteAdmin()).isTrue();
  }

  @Test
  void otherRolesOrAnUnexpectedClaimShapeDontMakeAnAdmin() throws IOException {
    Token otherRoles =
        Token.forUser(Logins.unique("heidi"))
            .claim("realm_access", Map.of("roles", List.of("default-roles", "developer")));
    Token flatClaim = Token.forUser(Logins.unique("ivan")).claim("realm_access", "admin");
    Token numericRole =
        Token.forUser(Logins.unique("judy")).claim("realm_access", Map.of("roles", 42));

    assertThat(github(otherRoles.serialize()).getMyself().isSiteAdmin()).isFalse();
    assertThat(github(flatClaim.serialize()).getMyself().isSiteAdmin()).isFalse();
    assertThat(github(numericRole.serialize()).getMyself().isSiteAdmin()).isFalse();
  }

  @Test
  void aChangedLoginClaimRenamesTheUser() throws IOException {
    String oldLogin = Logins.unique("kim");
    String newLogin = Logins.unique("kimberly");
    String subject = "subject-of-" + oldLogin;
    long id = github(Token.forUser(oldLogin).serialize()).getMyself().getId();

    GHMyself renamed = github(Token.forUser(newLogin).subject(subject).serialize()).getMyself();

    assertThat(renamed.getId()).isEqualTo(id);
    assertThat(renamed.getLogin()).isEqualTo(newLogin);
    assertThat(api().get("/users/" + oldLogin).status()).isEqualTo(404);
    assertThat(api().get("/users/" + newLogin).json().get("id").asLong()).isEqualTo(id);
  }

  @Test
  void changingOnlyTheCaseOfTheLoginIsARenameToo() throws IOException {
    String login = Logins.unique("leo");
    String subject = "subject-of-" + login;
    github(Token.forUser(login).serialize()).getMyself();

    GHMyself renamed =
        github(Token.forUser(login.toUpperCase()).subject(subject).serialize()).getMyself();

    assertThat(renamed.getLogin()).isEqualTo(login.toUpperCase());
  }

  @Test
  void aLoginThatBelongsToAnotherUserIsRefused() throws IOException {
    String login = Logins.unique("mallory");
    github(Token.forUser(login).serialize()).getMyself();

    // Same login, case-insensitively, but another subject. Real GitHub has no such case; the
    // simplest reasonable answer is to refuse the token and say why.
    Api.Response response =
        api().get("/user", Token.forUser(login.toUpperCase()).subject("someone-else"));

    assertThat(response.status()).isEqualTo(401);
    assertThat(response.json().get("message").asString())
        .isEqualTo(
            "The login '%s' already belongs to another account".formatted(login.toUpperCase()));
  }

  @Test
  void aRenameToALoginOfAnotherUserIsRefused() throws IOException {
    String taken = Logins.unique("niaj");
    String login = Logins.unique("olivia");
    github(Token.forUser(taken).serialize()).getMyself();
    github(Token.forUser(login).serialize()).getMyself();

    Api.Response response = api().get("/user", Token.forUser(taken).subject("subject-of-" + login));

    assertThat(response.status()).isEqualTo(401);
    assertThat(github(Token.forUser(login).serialize()).getMyself().getLogin()).isEqualTo(login);
  }

  @Test
  void concurrentFirstRequestsCreateOneUser() throws Exception {
    String login = Logins.unique("peggy");
    Token token = Token.forUser(login);
    List<Callable<Long>> requests =
        IntStream.range(0, 8)
            .<Callable<Long>>mapToObj(_ -> () -> github(token.serialize()).getMyself().getId())
            .toList();

    List<Long> ids;
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Long>> results = executor.invokeAll(requests);
      ids = results.stream().map(AuthenticatedUserTest::result).toList();
    }

    assertThat(ids).hasSize(8).containsOnly(ids.getFirst());
  }

  @Test
  void anonymousCallersAreToldToAuthenticate() {
    Api.Response response = api().get("/user");

    assertGitHubError(response, 401, "Requires authentication");
  }

  @Test
  void anUnknownAuthorizationSchemeIsAnonymous() {
    // As on real GitHub (observed): the header is ignored.
    Api.Response response =
        api().get("/user", "Authorization", "Foo " + Token.forUser("x").serialize());

    assertGitHubError(response, 401, "Requires authentication");
  }

  @Test
  void aSchemeWithoutATokenIsAnonymous() {
    assertGitHubError(
        api().get("/user", "Authorization", "Bearer"), 401, "Requires authentication");
  }

  @Test
  void anExpiredTokenIsRejected() {
    Api.Response response = api().get("/user", Token.forUser(Logins.unique("quinn")).expired());

    assertGitHubError(response, 401, "Bad credentials");
  }

  @Test
  void aTokenOfAnotherIssuerIsRejected() {
    Api.Response response =
        api().get("/user", Token.forUser(Logins.unique("rupert")).fromIssuer("another-issuer"));

    assertGitHubError(response, 401, "Bad credentials");
  }

  @Test
  void aTokenSignedByAnUnknownKeyIsRejected() {
    String token = Token.forUser(Logins.unique("sybil")).serializeSignedByUnknownKey();

    Api.Response response = api().get("/user", "Authorization", "Bearer " + token);

    assertGitHubError(response, 401, "Bad credentials");
  }

  @Test
  void somethingThatIsNotAJwtIsRejected() {
    Api.Response response = api().get("/user", "Authorization", "token not-a-jwt");

    assertGitHubError(response, 401, "Bad credentials");
  }

  @Test
  void aTokenWithoutALoginClaimIsRejectedWithTheReason() {
    Api.Response response =
        api().get("/user", Token.forUser("trent").withoutClaim("preferred_username"));

    assertGitHubError(
        response, 401, "The token's 'preferred_username' claim is not a valid GitHub login: null");
  }

  @Test
  void aLoginClaimThatIsNoValidGitHubLoginIsRejectedWithTheReason() {
    for (String invalid :
        List.of(
            "victor@example.com", "-victor", "victor-", "vic--tor", "_victor", "a".repeat(40))) {
      Api.Response response = api().get("/user", Token.forUser(invalid));

      assertGitHubError(
          response,
          401,
          "The token's 'preferred_username' claim is not a valid GitHub login: " + invalid);
    }
  }

  @Test
  void theLongestValidLoginIsAccepted() throws IOException {
    String login = (Logins.unique("w").replace("-", "") + "x".repeat(39)).substring(0, 39);

    assertThat(github(Token.forUser(login).serialize()).getMyself().getLogin()).isEqualTo(login);
  }

  private static <T> T result(Future<T> future) {
    try {
      return future.get();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
