package eu.vnagy.hubstitute.server.tokens;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.Api.token;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** {@code POST}/{@code DELETE /admin/users/{username}/authorizations} (DESIGN.md §5). */
class ImpersonationTokensTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private String login;

  @BeforeEach
  void setUp() {
    bootstrap = new Bootstrap(api());
    login = bootstrap.createdUser("bob");
  }

  private String path() {
    return "/admin/users/" + login + "/authorizations";
  }

  @Test
  void aSiteAdminCreatesATokenForAUserWhoNeverLoggedIn() {
    Api.Response response =
        api().post(path(), json("scopes", List.of("repo")), bearer(bootstrap.admin()));

    assertThat(response.status()).isEqualTo(201);
    assertThat(response.json().get("scopes").get(0).asString()).isEqualTo("repo");
    assertThat(response.json().get("user").get("login").asString()).isEqualTo(login);
    String secret = response.json().get("token").asString();
    assertThat(api().get("/user", token(secret)).json().get("login").asString()).isEqualTo(login);
  }

  /**
   * GitHub Enterprise Server hands out the existing token again. hubstitute keeps only hashes, so
   * every call creates a new token.
   */
  @Test
  void everyCallCreatesANewToken() {
    assertThat(bootstrap.tokenFor(login)).isNotEqualTo(bootstrap.tokenFor(login));
  }

  @Test
  void missingScopesMeanNone() {
    Api.Response response = api().post(path(), "{}", bearer(bootstrap.admin()));

    assertThat(response.status()).isEqualTo(201);
    assertThat(response.json().get("scopes")).isEmpty();
  }

  @Test
  void deletingRevokesTheUsersImpersonationTokensOnly() {
    String impersonation = bootstrap.tokenFor(login);
    String own =
        api()
            .post("/authorizations", null, token(bootstrap.tokenFor(login)))
            .json()
            .get("token")
            .asString();

    Api.Response deleted = api().delete(path(), bearer(bootstrap.admin()));

    assertThat(deleted.status()).isEqualTo(204);
    assertGitHubError(api().get("/user", token(impersonation)), 401, "Bad credentials");
    assertThat(api().get("/user", token(own)).status()).isEqualTo(200);
  }

  @Test
  void onlyUsersGetTokens() {
    String org = bootstrap.organization("octo-org", login);

    for (String username : List.of(org, "nobody-here")) {
      String path = "/admin/users/" + username + "/authorizations";
      assertGitHubError(api().post(path, "{}", bearer(bootstrap.admin())), 404, "Not Found");
      assertGitHubError(api().delete(path, bearer(bootstrap.admin())), 404, "Not Found");
    }
  }

  @Test
  void onlySiteAdminsImpersonate() {
    Token someone = bootstrap.loggedInUser("mallory");

    assertGitHubError(
        api().post(path(), "{}", bearer(someone)), 403, "Must be a site administrator");
    assertGitHubError(api().delete(path(), bearer(someone)), 403, "Must be a site administrator");
  }
}
