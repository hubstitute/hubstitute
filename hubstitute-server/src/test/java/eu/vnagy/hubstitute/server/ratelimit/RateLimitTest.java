package eu.vnagy.hubstitute.server.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHRateLimit;
import org.kohsuke.github.GitHubBuilder;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /rate_limit} and the {@code x-ratelimit-*} headers (DESIGN.md §4): generous fixed
 * limits that never run out, until phase 9's simulation.
 */
class RateLimitTest extends IntegrationTest {

  @Test
  void aRealClientReadsItsRateLimit() throws Exception {
    Bootstrap bootstrap = new Bootstrap(api());
    String pat = bootstrap.tokenFor(bootstrap.login(bootstrap.loggedInUser("alice")), "repo");

    GHRateLimit limit = githubWithOAuthToken(pat).getRateLimit();

    assertThat(limit.getCore().getLimit()).isEqualTo(5000);
    assertThat(limit.getCore().getRemaining()).isEqualTo(5000);
    assertThat(limit.getCore().getResetDate().toInstant())
        .isCloseTo(Instant.now().plusSeconds(3600), within(java.time.Duration.ofHours(1)));
    assertThat(limit.getSearch().getLimit()).isEqualTo(30);
    assertThat(limit.getGraphQL().getLimit()).isEqualTo(5000);
    assertThat(limit.getIntegrationManifest().getLimit()).isEqualTo(5000);

    GHRateLimit anonymous = new GitHubBuilder().withEndpoint(baseUrl()).build().getRateLimit();
    assertThat(anonymous.getCore().getLimit()).isEqualTo(60);
    assertThat(anonymous.getSearch().getLimit()).isEqualTo(10);
  }

  @Test
  void responsesCarryTheHeaders() {
    Bootstrap bootstrap = new Bootstrap(api());
    String login = bootstrap.login(bootstrap.loggedInUser("alice"));
    String pat = bootstrap.tokenFor(login, "repo");

    Api.Response user = api().get("/users/" + login, Api.token(pat));
    assertThat(user.header("x-ratelimit-limit")).isEqualTo("5000");
    assertThat(user.header("x-ratelimit-remaining")).isEqualTo("5000");
    assertThat(user.header("x-ratelimit-used")).isEqualTo("0");
    assertThat(user.header("x-ratelimit-resource")).isEqualTo("core");
    long reset = Long.parseLong(user.header("x-ratelimit-reset"));
    assertThat(reset)
        .isBetween(Instant.now().getEpochSecond(), Instant.now().getEpochSecond() + 3600);

    Api.Response anonymous = api().get("/users/" + login);
    assertThat(anonymous.header("x-ratelimit-limit")).isEqualTo("60");
    assertThat(anonymous.header("x-ratelimit-remaining")).isEqualTo("60");

    // Asking doesn't count; its own headers are core's.
    Api.Response rateLimit = api().get("/rate_limit", Api.token(pat));
    assertThat(rateLimit.status()).isEqualTo(200);
    JsonNode resources = rateLimit.json().get("resources");
    assertThat(resources.get("core").get("used").asInt()).isZero();
    assertThat(resources.get("core").get("reset").asString())
        .isEqualTo(rateLimit.header("x-ratelimit-reset"));
    assertThat(rateLimit.header("x-ratelimit-limit")).isEqualTo("5000");
    // The description has no deprecated top-level "rate", so neither has hubstitute.
    assertThat(rateLimit.json().has("rate")).isFalse();

    // Admin and git endpoints aren't GitHub's REST API: no headers.
    assertThat(api().get("/_hubstitute/health").header("x-ratelimit-limit")).isNull();
  }
}
