package eu.vnagy.hubstitute.server.actions.act;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import eu.vnagy.hubstitute.server.testsupport.Api;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * With {@code fallback-action-url} empty, actions come from hubstitute only (DESIGN.md §8): one it
 * doesn't have fails the run, even if the fallback server has it.
 */
@EnabledIf(value = ActTest.ENABLED, disabledReason = "the executor-act suite's")
@TestPropertySource(properties = "hubstitute.test.fallback-action-url=")
class ActWithoutFallbackTest extends ActTest {

  @Test
  void actionsHubstituteHasntFailTheRun() throws Exception {
    String upstream = login + "-upstream";
    FallbackGitServer.instance()
        .commit(upstream + "/hello", ActFallbackActionsTest.echo("hello"), "v1");
    commit(
        "main",
        ".github/workflows/offline.yml",
        """
        name: Offline
        on: workflow_dispatch
        jobs:
          use:
            runs-on: ubuntu-latest
            steps:
              - uses: UPSTREAM/hello@v1
        """
            .replace("UPSTREAM", upstream));

    long id = dispatched("offline.yml", "main");

    JsonNode run =
        await()
            .atMost(Duration.ofMinutes(1))
            .until(() -> run(id), r -> r.get("status").asString().equals("completed"));
    assertThat(run.get("conclusion").asString()).isEqualTo("failure");
    Api.Response jobs = api().get(actions + "/runs/" + id + "/jobs", owner);
    JsonNode job = jobs.json().get("jobs").get(0);
    Api.Response redirect = api().get(actions + "/jobs/" + job.get("id").asLong() + "/logs", owner);
    String location = redirect.header("Location");
    assertThat(api().get(location.substring(location.indexOf("/_hubstitute/"))).body())
        .contains(
            "Error: Unable to resolve action " + upstream + "/hello@v1: it is not on hubstitute\n");
  }
}
