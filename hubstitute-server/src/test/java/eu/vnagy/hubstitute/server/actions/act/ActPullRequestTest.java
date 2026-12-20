package eu.vnagy.hubstitute.server.actions.act;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import eu.vnagy.hubstitute.server.testsupport.Api;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import tools.jackson.databind.JsonNode;

/**
 * A {@code pull_request} run in act (DESIGN.md §8): it runs the merge commit, on {@code
 * refs/pull/N/merge}, with both branches' files checked out; and a {@code push} run on its branch.
 */
@EnabledIf(value = ActTest.ENABLED, disabledReason = "the executor-act suite's")
class ActPullRequestTest extends ActTest {

  @Test
  void aPullRequestRunsItsMergeCommit() throws Exception {
    commit(
        "main",
        ".github/workflows/pr.yml",
        """
        name: PR
        on: pull_request
        jobs:
          check:
            runs-on: ubuntu-latest
            steps:
              - uses: actions/checkout@v4
              - name: Show
                shell: sh
                run: |
                  echo "ref=$GITHUB_REF sha=$GITHUB_SHA event=$GITHUB_EVENT_NAME"
                  echo "head_ref=$GITHUB_HEAD_REF base_ref=$GITHUB_BASE_REF"
                  cat base.txt feature.txt
        """);
    commit("main", "base.txt", "from the base\n");
    local.checkoutNewBranch("feature");
    commit("feature", "feature.txt", "from the feature\n");
    local.checkout("main");
    commit("main", "base.txt", "from the base, later\n");

    Api.Response pr =
        api()
            .post(
                repo + "/pulls",
                json("title", "Feature", "head", "feature", "base", "main"),
                bearer(owner));
    assertThat(pr.status()).as(pr.body()).isEqualTo(201);
    int number = pr.json().get("number").asInt();
    String merge =
        api()
            .get(repo + "/git/ref/pull/" + number + "/merge", owner)
            .json()
            .get("object")
            .get("sha")
            .asString();

    JsonNode run = completed("pull_request");
    String log = log(run.get("id").asLong());
    assertThat(run.get("conclusion").asString()).as(log).isEqualTo("success");
    assertThat(log)
        .contains("ref=refs/pull/" + number + "/merge sha=" + merge + " event=pull_request")
        .contains("head_ref=feature base_ref=main")
        .contains("from the base, later")
        .contains("from the feature");
  }

  private JsonNode completed(String event) {
    return await()
        .atMost(Duration.ofMinutes(3))
        .until(
            () -> {
              JsonNode runs =
                  api().get(actions + "/runs?event=" + event, owner).json().get("workflow_runs");
              return runs.isEmpty() ? null : runs.get(0);
            },
            run -> run != null && run.get("status").asString().equals("completed"));
  }

  private String log(long runId) {
    StringBuilder log = new StringBuilder();
    for (JsonNode job : api().get(actions + "/runs/" + runId + "/jobs", owner).json().get("jobs")) {
      String location =
          api()
              .get(actions + "/jobs/" + job.get("id").asLong() + "/logs", owner)
              .header("Location");
      log.append(api().get(location.substring(location.indexOf("/_hubstitute/"))).body());
    }
    return log.toString();
  }
}
