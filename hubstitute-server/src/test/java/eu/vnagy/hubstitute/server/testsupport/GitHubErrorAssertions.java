package eu.vnagy.hubstitute.server.testsupport;

import static org.assertj.core.api.Assertions.assertThat;

import tools.jackson.databind.JsonNode;

public final class GitHubErrorAssertions {

  private GitHubErrorAssertions() {}

  /** GitHub's error body, as observed: the generic documentation link, the status as a string. */
  public static void assertGitHubError(Api.Response response, int status, String message) {
    assertThat(response.status()).isEqualTo(status);
    JsonNode body = response.json();
    assertThat(body.get("message").asString()).isEqualTo(message);
    assertThat(body.get("documentation_url").asString()).isEqualTo("https://docs.github.com/rest");
    assertThat(body.get("status").asString()).isEqualTo(String.valueOf(status));
  }
}
