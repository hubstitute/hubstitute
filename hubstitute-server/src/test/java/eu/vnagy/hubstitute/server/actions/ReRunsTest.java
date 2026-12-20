package eu.vnagy.hubstitute.server.actions;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Token;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIf;
import tools.jackson.databind.JsonNode;

/**
 * Re-running runs, and their attempts (DESIGN.md §8), in the main suite: without an executor, a
 * re-run stays {@code queued}, and runs have no jobs. A run is completed here by cancelling it.
 * executor-act's suite re-runs a failed run for real.
 */
@DisabledIf(
    value = eu.vnagy.hubstitute.server.actions.act.ActTest.ENABLED,
    disabledReason = "runs stay queued only without an executor")
class ReRunsTest extends ActionsTestSupport {

  private static final String JOBS = "jobs:\n  noop:\n    runs-on: ubuntu-latest\n    steps: []\n";

  private String head;

  @BeforeEach
  void workflows() throws Exception {
    commit("main", ".github/workflows/issues.yml", "name: Issues\non: issues\n" + JOBS);
    head = commit("main", ".github/workflows/ci.yml", "name: CI\non: workflow_dispatch\n" + JOBS);
  }

  @Test
  void aCompletedRunIsReRunAsItsNextAttempt() {
    long id = dispatched("ci.yml", "main");
    JsonNode first = run(id);
    assertThat(first.get("run_attempt").asInt()).isEqualTo(1);
    assertThat(first.get("previous_attempt_url").isNull()).isTrue();
    cancel(id);

    Api.Response rerun = rerun(id, owner);

    assertThat(rerun.status()).as(rerun.body()).isEqualTo(201);
    assertThat(rerun.json().isEmpty()).isTrue();
    JsonNode run = run(id);
    assertThat(run.get("run_attempt").asInt()).isEqualTo(2);
    assertThat(run.get("status").asString()).isEqualTo("queued");
    assertThat(run.get("conclusion").isNull()).isTrue();
    assertThat(run.get("run_number").asInt()).isEqualTo(first.get("run_number").asInt());
    assertThat(run.get("previous_attempt_url").asString())
        .endsWith(actions + "/runs/" + id + "/attempts/1");
    assertThat(run.get("triggering_actor").get("login").asString()).isEqualTo(login);
    assertThat(run.get("created_at").asString()).isEqualTo(first.get("created_at").asString());

    // The earlier attempt stays as it ended.
    JsonNode attempt = attempt(id, 1);
    assertThat(attempt.get("id").asLong()).isEqualTo(id);
    assertThat(attempt.get("run_attempt").asInt()).isEqualTo(1);
    assertThat(attempt.get("status").asString()).isEqualTo("completed");
    assertThat(attempt.get("conclusion").asString()).isEqualTo("cancelled");
    assertThat(attempt.get("previous_attempt_url").isNull()).isTrue();
    assertThat(attempt(id, 2)).isEqualTo(run);

    // The latest attempt is the run's: cancelled and re-run again.
    cancel(id);
    assertThat(rerun(id, owner).status()).isEqualTo(201);
    assertThat(run(id).get("run_attempt").asInt()).isEqualTo(3);
    assertThat(attempt(id, 2).get("conclusion").asString()).isEqualTo("cancelled");
    assertThat(attempt(id, 2).get("previous_attempt_url").asString())
        .endsWith(actions + "/runs/" + id + "/attempts/1");
  }

  @Test
  void aReRunKeepsItsEventAndCommit() throws Exception {
    Api.Response issue = api().post(repo + "/issues", json("title", "Triage me"), bearer(owner));
    assertThat(issue.status()).isEqualTo(201);
    long id = idOf(api().get(actions + "/runs", owner).json().get("workflow_runs").get(0));
    cancel(id);
    // The default branch moves on: the re-run doesn't.
    commit("main", "later.txt", "later\n");

    assertThat(rerun(id, owner).status()).isEqualTo(201);

    JsonNode run = run(id);
    assertThat(run.get("event").asString()).isEqualTo("issues");
    assertThat(run.get("head_sha").asString()).isEqualTo(head);
    assertThat(run.get("display_title").asString()).isEqualTo("Triage me");
    assertThat(api().get(actions + "/runs", owner).json().get("total_count").asInt()).isEqualTo(1);
  }

  @Test
  void onlyCompletedRunsAreReRun() {
    long id = dispatched("ci.yml", "main");

    Api.Response rerun = rerun(id, owner);

    assertThat(rerun.status()).isEqualTo(403);
    assertThat(rerun.json().get("message").asString())
        .isEqualTo("This workflow run is not completed.");
    assertThat(run(id).get("run_attempt").asInt()).isEqualTo(1);
  }

  @Test
  void reRunningNeedsPushAccess() {
    long id = dispatched("ci.yml", "main");
    cancel(id);
    Token reader = bootstrap.loggedInUser("reader");

    assertThat(rerun(id, reader).status()).isEqualTo(403);
    assertThat(api().post(actions + "/runs/" + id + "/rerun", "{}").status()).isEqualTo(401);
    assertThat(api().patch(repo, json("private", true), bearer(owner)).status()).isEqualTo(200);
    assertThat(rerun(id, reader).status()).isEqualTo(404);
    assertThat(api().get(actions + "/runs/" + id + "/attempts/1", reader).status()).isEqualTo(404);
    assertThat(run(id).get("run_attempt").asInt()).isEqualTo(1);
  }

  @Test
  void unknownRunsAndAttemptsAreNotFound() {
    long id = dispatched("ci.yml", "main");
    cancel(id);
    rerun(id, owner);

    assertThat(rerun(0, owner).status()).isEqualTo(404);
    for (String attempt : new String[] {"0", "3", "abc"}) {
      assertThat(api().get(actions + "/runs/" + id + "/attempts/" + attempt, owner).status())
          .as(attempt)
          .isEqualTo(404);
      assertThat(
              api().get(actions + "/runs/" + id + "/attempts/" + attempt + "/jobs", owner).status())
          .as(attempt)
          .isEqualTo(404);
    }
    assertThat(api().get(actions + "/runs/0/attempts/1", owner).status()).isEqualTo(404);
  }

  @Test
  void eachAttemptHasItsOwnJobs() {
    long id = dispatched("ci.yml", "main");
    cancel(id);
    rerun(id, owner);

    // Without an executor, no attempt has jobs; the act suite has some.
    for (int attempt : new int[] {1, 2}) {
      Api.Response jobs =
          api().get(actions + "/runs/" + id + "/attempts/" + attempt + "/jobs", owner);
      assertThat(jobs.status()).as(jobs.body()).isEqualTo(200);
      assertThat(jobs.json().get("total_count").asInt()).isZero();
    }
    for (String filter : new String[] {"latest", "all"}) {
      Api.Response jobs = api().get(actions + "/runs/" + id + "/jobs?filter=" + filter, owner);
      assertThat(jobs.json().get("total_count").asInt()).isZero();
    }
  }

  private void cancel(long id) {
    Api.Response cancel = api().post(actions + "/runs/" + id + "/cancel", "{}", bearer(owner));
    assertThat(cancel.status()).as(cancel.body()).isEqualTo(202);
  }

  private Api.Response rerun(long id, Token token) {
    return api().post(actions + "/runs/" + id + "/rerun", "{}", bearer(token));
  }

  private JsonNode attempt(long id, int attempt) {
    Api.Response response = api().get(actions + "/runs/" + id + "/attempts/" + attempt, owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json();
  }

  private static long idOf(JsonNode run) {
    return run.get("id").asLong();
  }
}
