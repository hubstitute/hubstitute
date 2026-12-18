package eu.vnagy.hubstitute.server;

import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Logins;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Behaviour every endpoint shares (DESIGN.md §4). */
class ApiConventionsTest extends IntegrationTest {

  @Test
  void everyResponseHasARequestIdInGitHubsFormat() {
    Set<String> ids = new HashSet<>();
    for (String path : new String[] {"/users/x", "/no-such-path", "/_hubstitute/health"}) {
      String id = api().get(path).header("X-GitHub-Request-Id");

      assertThat(id).matches("[0-9A-F]{4}:[0-9A-F]{6}:[0-9A-F]{6}:[0-9A-F]{7}:[0-9A-F]{8}");
      ids.add(id);
    }
    assertThat(ids).hasSize(3);
  }

  @Test
  void requestsWithoutAnApiVersionGetTheLatest() {
    Api.Response response = api().get("/users/x");

    assertThat(response.header("X-GitHub-Api-Version-Selected")).isEqualTo("2026-03-10");
  }

  @Test
  void theOlderVersionCommonClientsPinIsAccepted() {
    // gh and Octokit send 2022-11-28. hubstitute answers it with the latest behaviour.
    Api.Response response =
        api().get("/users/" + Logins.unique("x"), "X-GitHub-Api-Version", "2022-11-28");

    assertThat(response.status()).isEqualTo(404);
    assertThat(response.header("X-GitHub-Api-Version-Selected")).isEqualTo("2022-11-28");
  }

  @Test
  void anUnsupportedApiVersionIsRejected() {
    // GitHub's documentation: unsupported versions get 400. The message is ours.
    Api.Response response = api().get("/user", "X-GitHub-Api-Version", "2021-01-01");

    assertGitHubError(
        response,
        400,
        "API version '2021-01-01' is not supported. Supported versions: 2022-11-28, 2026-03-10");
  }

  @Test
  void theApiVersionIsCheckedBeforeCredentials() {
    Api.Response response =
        api().get("/user", "X-GitHub-Api-Version", "banana", "Authorization", "Bearer not-a-token");

    assertThat(response.status()).isEqualTo(400);
  }

  @Test
  void theAdminApiDoesNotCareAboutApiVersions() {
    Api.Response response = api().get("/_hubstitute/health", "X-GitHub-Api-Version", "banana");

    assertThat(response.status()).isEqualTo(200);
  }

  @Test
  void unknownPathsGetGitHubsNotFound() {
    assertGitHubError(api().get("/no/such/path"), 404, "Not Found");
  }

  @Test
  void unsupportedMethodsOnKnownPathsGetNotFoundToo() {
    // Real GitHub answers 404, not 405 (observed).
    assertGitHubError(api().send("DELETE", "/users/octocat"), 404, "Not Found");
  }

  @Test
  void jsonIsAlwaysApplicationJson() {
    Api.Response response =
        api().get("/users/" + Logins.unique("x"), "Accept", "application/vnd.github+json");

    assertThat(response.header("Content-Type")).startsWith("application/json");
  }

  @Test
  void urlsAreBuiltFromTheExternalUrlNotFromTheRequest() {
    String login = Logins.unique("alice");
    api().get("/user", Token.forUser(login));
    // hubstitute.external-url is http://localhost:<port>; this request goes to 127.0.0.1.
    Api.Response response =
        new Api(baseUrl().replace("localhost", "127.0.0.1")).get("/users/" + login);

    assertThat(response.json().get("url").asString()).isEqualTo(baseUrl() + "/users/" + login);
  }

  @Test
  void theAdminApiNeedsCredentials() {
    assertGitHubError(api().get("/_hubstitute/anything"), 401, "Requires authentication");
  }

  @Test
  void theAdminApiNeedsASiteAdmin() {
    Api.Response response = api().get("/_hubstitute/anything", Token.forUser(Logins.unique("eve")));

    assertGitHubError(response, 403, "Must be a site administrator");
  }

  @Test
  void siteAdminsGetPastTheAdminApiCheck() {
    Api.Response response =
        api().get("/_hubstitute/anything", Token.forUser(Logins.unique("root")).admin());

    assertGitHubError(response, 404, "Not Found");
  }
}
