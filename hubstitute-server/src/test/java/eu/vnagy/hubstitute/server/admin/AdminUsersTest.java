package eu.vnagy.hubstitute.server.admin;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Logins;
import eu.vnagy.hubstitute.server.testsupport.Token;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** {@code POST /admin/users}: users a site admin creates before they log in (DESIGN.md §5). */
class AdminUsersTest extends IntegrationTest {

  private Bootstrap bootstrap;

  @BeforeEach
  void setUp() {
    bootstrap = new Bootstrap(api());
  }

  private Api.Response createUser(String body) {
    return api().post("/admin/users", body, bearer(bootstrap.admin()));
  }

  @Test
  void aSiteAdminCreatesAUser() {
    String login = Logins.unique("erin");

    Api.Response response = createUser(json("login", login, "email", login + "@example.com"));

    assertThat(response.status()).isEqualTo(201);
    JsonNode user = response.json();
    assertThat(user.get("login").asString()).isEqualTo(login);
    assertThat(user.get("id").asLong()).isPositive();
    assertThat(user.get("type").asString()).isEqualTo("User");
    assertThat(user.get("site_admin").asBoolean()).isFalse();
    assertThat(user.get("url").asString()).isEqualTo(baseUrl() + "/users/" + login);
    assertThat(api().get("/users/" + login).json().get("id").asLong())
        .isEqualTo(user.get("id").asLong());
  }

  /** As GitHub Enterprise Server documents it. */
  @Test
  void theLoginIsNormalised() {
    String login = Logins.unique("octo");

    Api.Response response = createUser(json("login", "_" + login.replace("-", "_") + "__"));

    assertThat(response.status()).isEqualTo(201);
    assertThat(response.json().get("login").asString()).isEqualTo(login);
  }

  @Test
  void theFirstLoginOfThatUserClaimsIt() {
    String login = bootstrap.createdUser("frank");
    long id = api().get("/users/" + login).json().get("id").asLong();

    Api.Response me =
        api().get("/user", Token.forUser(login.toUpperCase()).claim("name", "Frank Example"));

    assertThat(me.status()).isEqualTo(200);
    assertThat(me.json().get("id").asLong()).isEqualTo(id);
    // The token wins: the login's case and the profile come from the identity provider.
    assertThat(me.json().get("login").asString()).isEqualTo(login.toUpperCase());
    assertThat(me.json().get("name").asString()).isEqualTo("Frank Example");
    // Claimed for good: another subject with the same login doesn't get it.
    assertGitHubError(
        api().get("/user", Token.forUser(login).subject("someone-else")),
        401,
        "The login '%s' already belongs to another account".formatted(login));
  }

  @Test
  void aMissingLoginIsAValidationError() {
    assertValidationFailed(
        createUser(json("email", "x@example.com")), "User", "login", "missing_field");
  }

  @Test
  void aLoginThatStaysInvalidAfterNormalisationIsAValidationError() {
    assertValidationFailed(createUser(json("login", "___")), "User", "login", "invalid");
    assertValidationFailed(createUser(json("login", "a".repeat(40))), "User", "login", "invalid");
  }

  @Test
  void aTakenLoginIsAValidationError() {
    String login = bootstrap.createdUser("grace");

    assertValidationFailed(
        createUser(json("login", login.toUpperCase())), "User", "login", "already_exists");
  }

  @Test
  void aTakenEmailIsAValidationError() {
    String email = Logins.unique("heidi") + "@example.com";
    assertThat(createUser(json("login", Logins.unique("heidi"), "email", email)).status())
        .isEqualTo(201);

    assertValidationFailed(
        createUser(json("login", Logins.unique("heidi"), "email", email.toUpperCase())),
        "User",
        "email",
        "already_exists");
  }

  /** hubstitute doesn't suspend users: refusing is clearer than ignoring the flag. */
  @Test
  void suspendedUsersAreRefused() {
    Api.Response response = createUser(json("login", Logins.unique("ivan"), "suspended", true));

    assertValidationFailed(response, "User", "suspended", "custom");
    assertThat(response.json().get("errors").get(0).get("message").asString())
        .isEqualTo("hubstitute doesn't suspend users");
    assertThat(createUser(json("login", Logins.unique("ivan"), "suspended", false)).status())
        .isEqualTo(201);
  }

  @Test
  void aBodyThatIsNotJsonIsRefused() {
    assertGitHubError(createUser("{not json"), 400, "Problems parsing JSON");
  }

  /** Like on GitHub, where {@code curl -d} (a form content type) works with JSON bodies. */
  @Test
  void theBodyIsJsonWhateverTheContentTypeSays() {
    for (String contentType : new String[] {"application/x-www-form-urlencoded", "text/plain"}) {
      String login = Logins.unique("kim");
      Api.Response response =
          api()
              .post(
                  "/admin/users",
                  json("login", login),
                  "Authorization",
                  "Bearer " + bootstrap.admin().serialize(),
                  "Content-Type",
                  contentType);
      assertThat(response.status()).as(response.body()).isEqualTo(201);
      assertThat(response.json().get("login").asString()).isEqualTo(login);
    }
  }

  /** Not an object at all: no field to blame, so it's treated like a body that isn't JSON. */
  @Test
  void aBodyThatIsNotAnObjectIsRefused() {
    assertGitHubError(createUser("[]"), 400, "Problems parsing JSON");
  }

  @Test
  void aValueOfTheWrongTypeIsAValidationError() {
    assertValidationFailed(
        createUser(json("login", Logins.unique("judy"), "suspended", "maybe")),
        null,
        "suspended",
        "invalid");
  }

  @Test
  void onlySiteAdminsMayCreateUsers() {
    String body = json("login", Logins.unique("mallory"));

    assertGitHubError(
        api().post("/admin/users", body, bearer(Token.forUser(Logins.unique("mallory")))),
        403,
        "Must be a site administrator");
    assertGitHubError(api().post("/admin/users", body), 401, "Requires authentication");
  }
}
