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
 * An "issue ops" workflow (DESIGN.md §8): opening an issue runs it, it reads the event payload, and
 * comments back with its {@code GITHUB_TOKEN}, which starts no further run.
 */
@EnabledIf(value = ActTest.ENABLED, disabledReason = "the executor-act suite's")
class ActIssueOpsTest extends ActTest {

  private static final Duration RUN_TIMEOUT = Duration.ofMinutes(3);

  @Test
  void anIssueOpsWorkflowReadsTheIssueAndCommentsBackWithoutTriggeringItself() throws Exception {
    commit(
        "main",
        ".github/workflows/comments.yml",
        """
        name: Comments
        on: issue_comment
        jobs:
          noop:
            runs-on: ubuntu-latest
            steps:
              - run: echo commented
                shell: sh
        """);
    String head =
        commit(
            "main",
            ".github/workflows/issue-ops.yml",
            """
            name: Issue ops
            on:
              issues:
                types: [opened, edited]
            defaults:
              run:
                shell: sh
            jobs:
              handle:
                if: contains(github.event.issue.title, '[Request]')
                runs-on: ubuntu-latest
                env:
                  GITHUB_TOKEN: ${{ secrets.GITHUB_TOKEN }}
                steps:
                  - name: Read the event
                    run: >
                      echo "event ${{ github.event_name }} ${{ github.event.action }}
                      #${{ github.event.issue.number }} ${{ github.event.issue.title }}
                      by ${{ github.event.sender.login }}
                      in ${{ github.event.repository.full_name }}"
                  - name: Comment back
                    run: |
                      wget -q -O - --header "Authorization: Bearer $GITHUB_TOKEN" \\
                        --header "Content-Type: application/json" \\
                        --post-data '{"body":"Done: ${{ github.event.issue.title }}"}' \\
                        "$GITHUB_API_URL/repos/$GITHUB_REPOSITORY/issues/${{ github.event.issue.number }}/comments"
            """);

    Api.Response created =
        api().post(repo + "/issues", json("title", "[Request] a database"), bearer(owner));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    int number = created.json().get("number").asInt();

    JsonNode run =
        await()
            .atMost(RUN_TIMEOUT)
            .until(
                () -> runs().get(0),
                r -> r != null && r.get("status").asString().equals("completed"));
    long runId = run.get("id").asLong();
    String log = log(runId);
    assertThat(run.get("conclusion").asString()).as(log).isEqualTo("success");
    assertThat(run.get("event").asString()).isEqualTo("issues");
    assertThat(run.get("head_sha").asString()).isEqualTo(head);
    assertThat(log)
        .contains(
            "event issues opened #"
                + number
                + " [Request] a database by "
                + login
                + " in "
                + login
                + "/example-repo");

    JsonNode comments = api().get(repo + "/issues/" + number + "/comments", owner).json();
    assertThat(comments).hasSize(1);
    assertThat(comments.get(0).get("body").asString()).isEqualTo("Done: [Request] a database");
    assertThat(comments.get(0).get("user").get("login").asString()).isEqualTo(login);
    // The comment was made with the run's GITHUB_TOKEN: no issue_comment run. Runs are created
    // with the change, so there's nothing to wait for.
    assertThat(runs()).hasSize(1);
  }

  private JsonNode runs() {
    Api.Response response = api().get(actions + "/runs", owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json().get("workflow_runs");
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
