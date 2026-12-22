package eu.vnagy.hubstitute.server.actions.act;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.LocalGit.token;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import tools.jackson.databind.JsonNode;

/**
 * Actions hubstitute doesn't have come from the fallback server (DESIGN.md §8), github.com by
 * default, here a {@link FallbackGitServer}: at the top level, inside local composite actions, by
 * tag or by commit. hubstitute's own repository wins; one without the ref falls back.
 */
@EnabledIf(value = ActTest.ENABLED, disabledReason = "the executor-act suite's")
class ActFallbackActionsTest extends ActTest {

  private static final Duration RUN_TIMEOUT = Duration.ofMinutes(3);

  /** A composite action that echoes {@code text}. */
  static String echo(String text) {
    return """
    name: Echo
    runs:
      using: composite
      steps:
        - run: echo "%s"
          shell: sh
    """
        .formatted(text);
  }

  @Test
  void actionsHubstituteHasntComeFromTheFallback() throws Exception {
    FallbackGitServer fallback = FallbackGitServer.instance();
    String upstream = login + "-upstream";
    fallback.commit(upstream + "/hello", echo("hello from the fallback, v1"), "v1");
    String pinned = fallback.commit(upstream + "/hello", echo("hello from a pinned commit"));
    // On both: hubstitute's v1 wins; v2 is only on the fallback.
    fallback.commit(login + "/both", echo("both v1 from the fallback"), "v1");
    fallback.commit(login + "/both", echo("both v2 from the fallback"), "v2");
    assertThat(api().post("/user/repos", json("name", "both"), bearer(owner)).status())
        .isEqualTo(201);
    try (LocalGit action = LocalGit.init()) {
      action.commit("action.yml", echo("both v1 from hubstitute"), "Action");
      action.lightweightTag("v1");
      action.push(
          baseUrl() + "/" + login + "/both.git",
          token(pat),
          "refs/heads/main:refs/heads/main",
          "refs/tags/v1:refs/tags/v1");
    }
    local.commit(
        ".github/actions/local/action.yml",
        """
        name: Local
        runs:
          using: composite
          steps:
            - uses: UPSTREAM/hello@PINNED
        """
            .replace("UPSTREAM", upstream)
            .replace("PINNED", pinned),
        "Local action");
    commit(
        "main",
        ".github/workflows/fallback.yml",
        """
        name: Fallback
        on: workflow_dispatch
        jobs:
          use:
            runs-on: ubuntu-latest
            steps:
              - uses: actions/checkout@v4
              - uses: UPSTREAM/hello@v1
              - uses: ./.github/actions/local
              - uses: LOGIN/both@v1
              - uses: LOGIN/both@v2
        """
            .replace("UPSTREAM", upstream)
            .replace("LOGIN", login));

    long first = dispatched("fallback.yml", "main");
    JsonNode run = completed(first);
    String log = log(jobs(first).get(0));
    assertThat(run.get("conclusion").asString()).as(log).isEqualTo("success");
    assertThat(log)
        .contains("hello from the fallback, v1")
        .contains("hello from a pinned commit")
        .contains("both v1 from hubstitute")
        .contains("both v2 from the fallback")
        .doesNotContain("both v1 from the fallback");

    // Fetched once: the commit is kept, the tags are fresh for an hour, and so is the fallback's
    // answer that it hasn't actions/checkout.
    int requests = fallback.requests();
    long second = dispatched("fallback.yml", "main");
    assertThat(completed(second).get("conclusion").asString())
        .as(() -> log(jobs(second).get(0)))
        .isEqualTo("success");
    assertThat(fallback.requests()).isEqualTo(requests);
  }

  /**
   * As on GitHub, a job whose action is nowhere fails in its set-up, naming the action, once. The
   * run fails before act starts, so the other {@code uses:} here (on the fallback without the ref,
   * a commit nobody has, a Docker image, local actions outside the workspace, missing, or with an
   * {@code action.yaml}, another directory of a resolved repository) are only resolved, not run;
   * and so is the job with service containers, which gets {@code server-host-alias} through {@code
   * /etc/hosts}.
   */
  @Test
  void anActionThatIsNowhereFailsTheRun() throws Exception {
    FallbackGitServer fallback = FallbackGitServer.instance();
    String upstream = login + "-upstream";
    fallback.commit(upstream + "/partial", echo("partial v1"), "v1");
    local.commit(
        ".github/actions/yaml/action.yaml",
        """
        name: YAML
        runs:
          using: composite
          steps:
            - uses: 42
            - uses: LOGIN-nobody/nothing/sub@v1
        """
            .replace("LOGIN", login),
        "Local action with an action.yaml");
    commit(
        "main",
        ".github/workflows/nowhere.yml",
        """
        name: Nowhere
        on: workflow_dispatch
        jobs:
          use:
            name: Uses it
            runs-on: ubuntu-latest
            steps:
              - uses: LOGIN-nobody/nothing@v1
              - uses: LOGIN-nobody/nothing@v1
              - uses: UPSTREAM/partial@v9
              - uses: UPSTREAM/never@0123456789abcdef0123456789abcdef01234567
              - uses: UPSTREAM/partial@v1
              - uses: UPSTREAM/partial/sub@v1
              - uses: actions/checkout@no-such-ref
              - uses: docker://alpine:3
              - uses: ./../outside
              - uses: ./.github/actions/missing
              - uses: ./.github/actions/yaml
          other:
            runs-on: ubuntu-latest
            steps:
              - run: echo never
          served:
            runs-on: ubuntu-latest
            services:
              db:
                image: alpine:3
            steps:
              - run: echo never
        """
            .replace("UPSTREAM", upstream)
            .replace("LOGIN", login));

    long id = dispatched("nowhere.yml", "main");

    assertThat(completed(id).get("conclusion").asString()).isEqualTo("failure");
    JsonNode jobs = jobs(id);
    assertThat(jobs.valueStream().map(job -> job.get("name").asString()))
        .containsExactly("Uses it", "other", "served");
    String where = ": it is not on hubstitute or " + fallback.url() + "\n";
    for (JsonNode job : jobs) {
      assertThat(job.get("conclusion").asString()).isEqualTo("failure");
      assertThat(job.get("steps").get(0).get("name").asString()).isEqualTo("Set up job");
      assertThat(job.get("steps").get(0).get("conclusion").asString()).isEqualTo("failure");
      String log = log(job);
      assertThat(log.lines().filter(line -> line.contains("Error: Unable to resolve action")))
          .as(log)
          .hasSize(3);
      assertThat(log)
          .contains("Error: Unable to resolve action " + login + "-nobody/nothing@v1" + where)
          .contains("Error: Unable to resolve action " + upstream + "/partial@v9" + where)
          .contains(
              "Error: Unable to resolve action "
                  + upstream
                  + "/never@0123456789abcdef0123456789abcdef01234567"
                  + where);
    }
  }

  private JsonNode completed(long id) {
    return await()
        .atMost(RUN_TIMEOUT)
        .until(() -> run(id), run -> run.get("status").asString().equals("completed"));
  }

  private JsonNode jobs(long id) {
    Api.Response response = api().get(actions + "/runs/" + id + "/jobs", owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json().get("jobs");
  }

  private String log(JsonNode job) {
    Api.Response redirect = api().get(actions + "/jobs/" + job.get("id").asLong() + "/logs", owner);
    assertThat(redirect.status()).isEqualTo(302);
    String location = redirect.header("Location");
    return api().get(location.substring(location.indexOf("/_hubstitute/"))).body();
  }
}
