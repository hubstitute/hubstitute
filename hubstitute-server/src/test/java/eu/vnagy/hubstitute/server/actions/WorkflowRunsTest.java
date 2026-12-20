package eu.vnagy.hubstitute.server.actions;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.SignedUrls;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIf;
import tools.jackson.databind.JsonNode;

/**
 * Dispatching, listing, reading and cancelling runs, in the main suite: without an executor, so
 * runs stay {@code queued} (DESIGN.md §8). executor-act's suite runs them.
 */
@DisabledIf(
    value = eu.vnagy.hubstitute.server.actions.act.ActTest.ENABLED,
    disabledReason = "runs stay queued only without an executor")
class WorkflowRunsTest extends ActionsTestSupport {

  private static final String CI =
      """
      name: CI
      on:
        workflow_dispatch:
          inputs:
            greeting:
              default: hello
            target:
              required: false
      jobs:
        build:
          runs-on: ubuntu-latest
          steps:
            - run: echo hello
      """;

  private static final String DEPLOY =
      """
      name: Deploy
      on:
        workflow_dispatch:
          inputs:
            environment:
              required: true
            region:
              required: true
              default: eu
      jobs: {}
      """;

  private String head;

  @BeforeEach
  void workflows() throws Exception {
    commit("main", ".github/workflows/deploy.yml", DEPLOY);
    commit("main", ".github/workflows/issues.yml", "on: [issues]\njobs: {}\n");
    head = commit("main", ".github/workflows/ci.yml", CI);
  }

  @Test
  void aDispatchedRunStaysQueuedWithoutAnExecutor() {
    Api.Response response = dispatch("ci.yml", json("ref", "main"));

    assertThat(response.status()).as(response.body()).isEqualTo(200);
    long id = response.json().get("workflow_run_id").asLong();
    assertThat(response.json().get("run_url").asString()).endsWith(actions + "/runs/" + id);
    assertThat(response.json().get("html_url").asString())
        .endsWith("/" + login + "/example-repo/actions/runs/" + id);

    JsonNode run = run(id);
    assertThat(run.get("status").asString()).isEqualTo("queued");
    assertThat(run.get("conclusion").isNull()).isTrue();
    assertThat(run.get("name").asString()).isEqualTo("CI");
    assertThat(run.get("display_title").asString()).isEqualTo("CI");
    assertThat(run.get("event").asString()).isEqualTo("workflow_dispatch");
    assertThat(run.get("head_branch").asString()).isEqualTo("main");
    assertThat(run.get("head_sha").asString()).isEqualTo(head);
    assertThat(run.get("path").asString()).isEqualTo(".github/workflows/ci.yml");
    assertThat(run.get("run_number").asInt()).isEqualTo(1);
    assertThat(run.get("run_attempt").asInt()).isEqualTo(1);
    assertThat(run.get("actor").get("login").asString()).isEqualTo(login);
    assertThat(run.get("triggering_actor").get("login").asString()).isEqualTo(login);
    assertThat(run.get("head_commit").get("id").asString()).isEqualTo(head);
    assertThat(run.get("head_commit").get("message").asString())
        .isEqualTo("Add .github/workflows/ci.yml");
    assertThat(run.get("repository").get("full_name").asString())
        .isEqualTo(login + "/example-repo");
    assertThat(run.get("head_repository").get("full_name").asString())
        .isEqualTo(login + "/example-repo");
    long workflowId = api().get(actions + "/workflows/ci.yml", owner).json().get("id").asLong();
    assertThat(run.get("workflow_id").asLong()).isEqualTo(workflowId);
    assertThat(run.get("workflow_url").asString()).endsWith(actions + "/workflows/" + workflowId);
    assertThat(run.get("jobs_url").asString()).endsWith(actions + "/runs/" + id + "/jobs");
    assertThat(run.get("cancel_url").asString()).endsWith(actions + "/runs/" + id + "/cancel");

    // Nothing picks the run up: it has no jobs.
    Api.Response jobs = api().get(actions + "/runs/" + id + "/jobs", owner);
    assertThat(jobs.status()).as(jobs.body()).isEqualTo(200);
    assertThat(jobs.json().get("total_count").asInt()).isZero();
    assertThat(api().get(actions + "/runs/" + id + "/jobs?filter=all", owner).status())
        .isEqualTo(200);
    assertThat(run(id).get("status").asString()).isEqualTo("queued");
  }

  @Test
  void runsAreNumberedPerWorkflow() {
    long first = dispatched("ci.yml", "main");
    long second = dispatched("ci.yml", "main");
    long deploy = dispatchedDeploy();

    assertThat(run(first).get("run_number").asInt()).isEqualTo(1);
    assertThat(run(second).get("run_number").asInt()).isEqualTo(2);
    assertThat(run(deploy).get("run_number").asInt()).isEqualTo(1);
  }

  @Test
  void aWorkflowIsDispatchedByIdOnABranchATagOrAFullRef() throws Exception {
    long workflowId = api().get(actions + "/workflows/ci.yml", owner).json().get("id").asLong();
    local.checkoutNewBranch("feature");
    String feature = commit("feature", "feature.txt", "feature\n");
    local.lightweightTag("v1");
    local.push(url, eu.vnagy.hubstitute.server.testsupport.LocalGit.token(pat), "refs/tags/v1");

    JsonNode onBranch = run(dispatched(String.valueOf(workflowId), "feature"));
    JsonNode onTag = run(dispatched("ci.yml", "v1"));
    JsonNode onRef = run(dispatched("ci.yml", "refs/heads/feature"));

    assertThat(onBranch.get("head_branch").asString()).isEqualTo("feature");
    assertThat(onBranch.get("head_sha").asString()).isEqualTo(feature);
    assertThat(onTag.get("head_branch").asString()).isEqualTo("v1");
    assertThat(onTag.get("head_sha").asString()).isEqualTo(feature);
    assertThat(onRef.get("head_branch").asString()).isEqualTo("feature");
  }

  @Test
  void dispatchInputsMustBeDeclaredAndRequiredOnesGiven() {
    assertUnprocessable(
        dispatch("ci.yml", json("ref", "main", "inputs", Map.of("other", "x"))),
        "Unexpected inputs provided: [\"other\"]");
    assertUnprocessable(
        dispatch("deploy.yml", json("ref", "main")), "Required input 'environment' not provided");

    // Declared ones, of any scalar type; a required input with a default may be left out.
    assertThat(
            dispatch(
                    "ci.yml",
                    json("ref", "main", "inputs", Map.of("greeting", "hi", "target", true)))
                .status())
        .isEqualTo(200);
    assertThat(dispatchedDeploy()).isPositive();

    assertInvalid(dispatch("ci.yml", json("ref", "main", "inputs", List.of("greeting"))), "inputs");
    assertInvalid(
        dispatch("ci.yml", json("ref", "main", "inputs", Map.of("greeting", List.of("hi")))),
        "inputs");
  }

  @Test
  void aDispatchNeedsAValidRefAndAWorkflowThatTakesDispatches() throws Exception {
    Api.Response missing = dispatch("ci.yml", json("inputs", Map.of()));
    assertThat(missing.status()).as(missing.body()).isEqualTo(422);
    assertThat(missing.json().get("errors").get(0).get("code").asString())
        .isEqualTo("missing_field");
    assertInvalid(dispatch("ci.yml", json("ref", 3)), "ref");
    assertThat(dispatch("ci.yml", "[]").status()).isEqualTo(400);
    assertThat(dispatch("ci.yml", null).status()).isEqualTo(400);

    assertUnprocessable(dispatch("ci.yml", json("ref", "nope")), "No ref found for: nope");
    assertUnprocessable(
        dispatch("issues.yml", json("ref", "main")),
        "Workflow does not have 'workflow_dispatch' trigger");
    assertThat(dispatch("other.yml", json("ref", "main")).status()).isEqualTo(404);

    // A branch that doesn't have the workflow file.
    local.checkout("main");
    local.git().branchCreate().setName("old").setStartPoint("HEAD~1").call();
    push("old");
    assertThat(dispatch("ci.yml", json("ref", "old")).status()).isEqualTo(404);
  }

  @Test
  void dispatchingNeedsPushAccessAndReadingReadAccess() throws Exception {
    long id = dispatched("ci.yml", "main");
    Token reader = bootstrap.loggedInUser("reader");

    assertThat(dispatchAs(reader).status()).isEqualTo(403);
    assertThat(api().post(actions + "/workflows/ci.yml/dispatches", json("ref", "main")).status())
        .isEqualTo(401);
    assertThat(api().post(actions + "/runs/" + id + "/cancel", "{}", bearer(reader)).status())
        .isEqualTo(403);
    // The repository is public: anyone may read its runs.
    assertThat(api().get(actions + "/runs/" + id).status()).isEqualTo(200);
    assertThat(api().get(actions + "/runs").status()).isEqualTo(200);

    assertThat(api().patch(repo, json("private", true), bearer(owner)).status()).isEqualTo(200);
    assertThat(api().get(actions + "/runs/" + id, reader).status()).isEqualTo(404);
    assertThat(dispatchAs(reader).status()).isEqualTo(404);
  }

  @Test
  void cancellingAQueuedRunNoExecutorHasCancelsItRightAway() {
    long id = dispatched("ci.yml", "main");

    Api.Response cancel = api().post(actions + "/runs/" + id + "/cancel", "{}", bearer(owner));

    assertThat(cancel.status()).as(cancel.body()).isEqualTo(202);
    JsonNode run = run(id);
    assertThat(run.get("status").asString()).isEqualTo("completed");
    assertThat(run.get("conclusion").asString()).isEqualTo("cancelled");

    Api.Response again = api().post(actions + "/runs/" + id + "/cancel", "{}", bearer(owner));
    assertThat(again.status()).as(again.body()).isEqualTo(409);
    assertThat(again.json().get("message").asString())
        .isEqualTo("Cannot cancel a workflow run that is completed.");
    assertThat(api().post(actions + "/runs/0/cancel", "{}", bearer(owner)).status()).isEqualTo(404);
  }

  @Test
  void runsAreListedNewestFirstAndFiltered() throws Exception {
    long first = dispatched("ci.yml", "main");
    long deploy = dispatchedDeploy();
    local.checkoutNewBranch("feature");
    String feature = commit("feature", "feature.txt", "feature\n");
    long onFeature = dispatched("ci.yml", "feature");
    assertThat(api().post(actions + "/runs/" + first + "/cancel", "{}", bearer(owner)).status())
        .isEqualTo(202);
    Token other = bootstrap.loggedInUser("other");
    String otherLogin = bootstrap.login(other);

    assertThat(ids("")).containsExactly(onFeature, deploy, first);
    assertThat(ids("?branch=feature")).containsExactly(onFeature);
    assertThat(ids("?head_sha=" + feature)).containsExactly(onFeature);
    assertThat(ids("?event=workflow_dispatch")).containsExactly(onFeature, deploy, first);
    assertThat(ids("?event=push")).isEmpty();
    // A status or a conclusion.
    assertThat(ids("?status=queued")).containsExactly(onFeature, deploy);
    assertThat(ids("?status=completed")).containsExactly(first);
    assertThat(ids("?status=cancelled")).containsExactly(first);
    assertThat(ids("?actor=" + login)).containsExactly(onFeature, deploy, first);
    assertThat(ids("?actor=" + otherLogin)).isEmpty();
    assertThat(ids("?actor=nobody-at-all")).isEmpty();
    // hubstitute has no check suites.
    assertThat(ids("?check_suite_id=1")).isEmpty();
    assertThat(ids("?exclude_pull_requests=true")).hasSize(3);
    assertInvalid(api().get(actions + "/runs?status=sleeping", owner), "status");

    // One workflow's.
    Api.Response ci = api().get(actions + "/workflows/ci.yml/runs", owner);
    assertThat(ci.status()).as(ci.body()).isEqualTo(200);
    assertThat(ci.json().get("total_count").asInt()).isEqualTo(2);
    assertThat(api().get(actions + "/workflows/other.yml/runs", owner).status()).isEqualTo(404);

    // Paginated.
    Api.Response page = api().get(actions + "/runs?per_page=2&page=2", owner);
    assertThat(page.json().get("total_count").asInt()).isEqualTo(3);
    assertThat(page.json().get("workflow_runs")).hasSize(1);
    assertThat(page.header("Link")).contains("rel=\"prev\"");
  }

  @Test
  void runsAreFilteredByWhenTheyWereCreated() {
    long id = dispatched("ci.yml", "main");
    String today = LocalDate.now(ZoneOffset.UTC).toString();
    String tomorrow = LocalDate.now(ZoneOffset.UTC).plusDays(1).toString();
    String yesterday = LocalDate.now(ZoneOffset.UTC).minusDays(1).toString();

    assertThat(ids("?created=" + today)).containsExactly(id);
    assertThat(ids("?created=" + yesterday)).isEmpty();
    assertThat(ids("?created=%3E%3D" + today)).containsExactly(id);
    assertThat(ids("?created=%3E" + today)).isEmpty();
    assertThat(ids("?created=%3C" + tomorrow)).containsExactly(id);
    assertThat(ids("?created=%3C" + today)).isEmpty();
    assertThat(ids("?created=%3C%3D" + today)).containsExactly(id);
    assertThat(ids("?created=" + yesterday + ".." + today)).containsExactly(id);
    assertThat(ids("?created=*.." + yesterday)).isEmpty();
    assertThat(ids("?created=" + today + "..*")).containsExactly(id);
    assertThat(ids("?created=" + yesterday + "T00:00:00Z.." + tomorrow + "T00:00:00Z"))
        .containsExactly(id);
    // Tomorrow's midnight at UTC-2 is 02:00 UTC, after now whatever the time of day (at UTC+2 it
    // would be today's 22:00 UTC).
    assertThat(ids("?created=%3E" + tomorrow + "T00:00:00-02:00")).isEmpty();
    assertInvalid(api().get(actions + "/runs?created=yesterday", owner), "created");
  }

  @Test
  void unknownRunsAndJobsAreNotFound() {
    long id = dispatched("ci.yml", "main");

    assertThat(api().get(actions + "/runs/" + (id + 1000), owner).status()).isEqualTo(404);
    assertThat(api().get(actions + "/runs/abc", owner).status()).isEqualTo(404);
    assertThat(api().get(actions + "/runs/abc/jobs", owner).status()).isEqualTo(404);
    assertInvalid(api().get(actions + "/runs/" + id + "/jobs?filter=first", owner), "filter");
    assertThat(api().get(actions + "/jobs/1", owner).status()).isEqualTo(404);
    assertThat(api().get(actions + "/jobs/abc", owner).status()).isEqualTo(404);
    assertThat(api().get(actions + "/jobs/1/logs", owner).status()).isEqualTo(404);
    // The log URL needs its token.
    assertThat(api().get("/_hubstitute/logs/1/0123456789").status()).isEqualTo(404);
    assertThat(api().get("/_hubstitute/logs/abc/0123456789").status()).isEqualTo(404);
    // Readable from any origin, as the web UI follows the redirect there (no run here has a log:
    // the act suite reads one).
    SignedUrls.assertReadableFromAnyOrigin(api(), "/_hubstitute/logs/1/0123456789");

    // Another repository's run.
    assertThat(api().post("/user/repos", json("name", "other-repo"), bearer(owner)).status())
        .isEqualTo(201);
    assertThat(api().get("/repos/" + login + "/other-repo/actions/runs/" + id, owner).status())
        .isEqualTo(404);
  }

  private long dispatchedDeploy() {
    Api.Response response =
        dispatch("deploy.yml", json("ref", "main", "inputs", Map.of("environment", "test")));
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json().get("workflow_run_id").asLong();
  }

  private Api.Response dispatchAs(Token token) {
    return api().post(actions + "/workflows/ci.yml/dispatches", json("ref", "main"), bearer(token));
  }

  private List<Long> ids(String query) {
    Api.Response response = api().get(actions + "/runs" + query, owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    List<Long> ids = new ArrayList<>();
    for (JsonNode run : response.json().get("workflow_runs")) {
      ids.add(run.get("id").asLong());
    }
    assertThat(response.json().get("total_count").asInt()).isEqualTo(ids.size());
    return ids;
  }

  private static void assertUnprocessable(Api.Response response, String message) {
    assertThat(response.status()).as(response.body()).isEqualTo(422);
    assertThat(response.json().get("message").asString()).isEqualTo(message);
  }

  private static void assertInvalid(Api.Response response, String field) {
    assertThat(response.status()).as(response.body()).isEqualTo(422);
    JsonNode error = response.json().get("errors").get(0);
    assertThat(error.get("field").asString()).isEqualTo(field);
    assertThat(error.get("code").asString()).isEqualTo("invalid");
  }
}
