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

  /**
   * An error whose schema in the description allows only {@code message} and {@code
   * documentation_url}.
   */
  public static void assertGitHubErrorWithoutStatus(
      Api.Response response, int status, String message) {
    assertThat(response.status()).isEqualTo(status);
    JsonNode body = response.json();
    assertThat(body.get("message").asString()).isEqualTo(message);
    assertThat(body.get("documentation_url").asString()).isEqualTo("https://docs.github.com/rest");
    assertThat(body.has("status")).isFalse();
  }

  /**
   * GitHub's {@code 422 Validation Failed}, with exactly one error. Its description's {@code
   * validation-error} has no {@code status}.
   */
  public static void assertValidationFailed(
      Api.Response response, String resource, String field, String code) {
    assertThat(response.status()).isEqualTo(422);
    JsonNode body = response.json();
    assertThat(body.get("message").asString()).isEqualTo("Validation Failed");
    assertThat(body.get("documentation_url").asString()).isEqualTo("https://docs.github.com/rest");
    assertThat(body.has("status")).isFalse();
    JsonNode errors = body.get("errors");
    assertThat(errors).hasSize(1);
    JsonNode error = errors.get(0);
    if (resource == null) {
      assertThat(error.has("resource")).isFalse();
    } else {
      assertThat(error.get("resource").asString()).isEqualTo(resource);
    }
    assertThat(error.get("field").asString()).isEqualTo(field);
    assertThat(error.get("code").asString()).isEqualTo(code);
  }
}
