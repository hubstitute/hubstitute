package eu.vnagy.hubstitute.server.actions.act;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.LocalGit.token;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.kohsuke.github.GHIssue;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GHWorkflowJob;
import org.kohsuke.github.GHWorkflowRun;
import org.kohsuke.github.GitHub;
import tools.jackson.databind.JsonNode;

/** Workflows really run, with act. */
@EnabledIf(value = ActTest.ENABLED, disabledReason = "the executor-act suite's")
class ActRunsTest extends ActTest {

  private static final Duration RUN_TIMEOUT = Duration.ofMinutes(3);

  private static final String STAND_IN =
      """
      name: Stand-in
      description: Stands in for an action that would reach the outside world.
      inputs:
        greeting:
          required: true
      runs:
        using: composite
        steps:
          - run: echo "stand-in says ${{ inputs.greeting }}"
            shell: sh
      """;

  @Test
  void aWorkflowChecksOutRunsAStandInAndCallsTheApiWithItsToken() throws Exception {
    standIn();
    String pinned = pinned();
    commit("main", "marker.txt", "the checked-out marker\n");
    String head =
        commit(
            "main",
            ".github/workflows/ci.yml",
            """
            name: CI
            on:
              workflow_dispatch:
                inputs:
                  greeting:
                    default: hello
            defaults:
              run:
                shell: sh
            jobs:
              build:
                runs-on: ubuntu-latest
                env:
                  GITHUB_TOKEN: ${{ secrets.GITHUB_TOKEN }}
                steps:
                  - uses: actions/checkout@v4
                  - run: cat marker.txt
                  - uses: LOGIN/stand-in@v1
                    with:
                      greeting: ${{ inputs.greeting }}
                  - uses: LOGIN/pinned@PINNED
                  - name: Call the API
                    run: |
                      wget -q -O - --header "Authorization: Bearer $GITHUB_TOKEN" \\
                        --header "Content-Type: application/json" \\
                        --post-data '{"title":"From the workflow"}' \\
                        "$GITHUB_API_URL/repos/$GITHUB_REPOSITORY/issues"
                      # The token works for this repository only.
                      ! wget -q -O - --header "Authorization: Bearer $GITHUB_TOKEN" \\
                        --header "Content-Type: application/json" \\
                        --post-data '{"content":"x"}' \\
                        "$GITHUB_API_URL/repos/LOGIN/stand-in/git/blobs"
            """
                .replace("LOGIN", login)
                .replace("PINNED", pinned));
    GitHub github = githubWithOAuthToken(pat);
    GHRepository repository = github.getRepository(login + "/example-repo");

    repository.getWorkflow("ci.yml").dispatch("main", Map.of("greeting", "hi there"));

    GHWorkflowRun run =
        await()
            .atMost(RUN_TIMEOUT)
            .until(
                () -> repository.queryWorkflowRuns().list().toList(),
                runs ->
                    runs.size() == 1
                        && runs.getFirst().getStatus() == GHWorkflowRun.Status.COMPLETED)
            .getFirst();
    assertThat(run.getConclusion()).as(log(run)).isEqualTo(GHWorkflowRun.Conclusion.SUCCESS);
    assertThat(run.getHeadSha()).isEqualTo(head);
    assertThat(run.getRunStartedAt()).isNotNull();

    List<GHWorkflowJob> jobs = run.listJobs().toList();
    assertThat(jobs).hasSize(1);
    GHWorkflowJob job = jobs.getFirst();
    assertThat(job.getName()).isEqualTo("build");
    assertThat(job.getConclusion()).isEqualTo(GHWorkflowRun.Conclusion.SUCCESS);
    assertThat(job.getCompletedAt()).isNotNull();
    List<String> steps = new ArrayList<>();
    for (GHWorkflowJob.Step step : job.getSteps()) {
      steps.add(step.getNumber() + " " + step.getName() + " " + step.getConclusion());
    }
    // Numbered as on GitHub. Unnamed steps are named as act names them: GitHub would put "Run "
    // in front.
    assertThat(steps)
        .containsExactly(
            "1 Set up job success",
            "2 actions/checkout@v4 success",
            "3 cat marker.txt success",
            "4 " + login + "/stand-in@v1 success",
            "5 " + login + "/pinned@" + pinned + " success",
            "6 Call the API success",
            "7 Complete job success");
    assertThat(repository.getWorkflowJob(job.getId()).getName()).isEqualTo("build");

    String log = job.downloadLogs(this::text);
    assertThat(log)
        .contains("the checked-out marker")
        .contains("stand-in says hi there")
        .contains("pinned says hello");

    // The workflow's API call: as the run's actor, the token gone with the run.
    GHIssue issue = repository.getIssue(1);
    assertThat(issue.getTitle()).isEqualTo("From the workflow");
    assertThat(issue.getUser().getLogin()).isEqualTo(login);
  }

  /**
   * Steps with an {@code id} (act reports them by it, not by their place) and skipped steps (which
   * act doesn't report) are listed, numbered by their place in the workflow, as on GitHub.
   */
  @Test
  void stepsWithIdsAndSkippedStepsAreListed() throws Exception {
    commit(
        "main",
        ".github/workflows/steps.yml",
        """
        name: Steps
        on: workflow_dispatch
        defaults:
          run:
            shell: sh
        jobs:
          build:
            runs-on: ubuntu-latest
            steps:
              - name: First
                id: first
                run: echo "said=hello" >> "$GITHUB_OUTPUT"
              - name: Only on failure
                if: failure()
                run: echo never
              - run: echo unnamed
              - name: Uses the output
                id: second
                run: test "${{ steps.first.outputs.said }}" = hello
        """);

    long id = dispatched("steps.yml", "main");

    assertThat(completed(id).get("conclusion").asString()).isEqualTo("success");
    List<String> steps = new ArrayList<>();
    for (JsonNode step : jobs(id).get(0).get("steps")) {
      steps.add(
          step.get("number").asInt()
              + " "
              + step.get("name").asString()
              + " "
              + step.get("status").asString()
              + " "
              + step.get("conclusion").asString("null"));
    }
    assertThat(steps)
        .containsExactly(
            "1 Set up job completed success",
            "2 First completed success",
            "3 Only on failure completed skipped",
            "4 echo unnamed completed success",
            "5 Uses the output completed success",
            "6 Complete job completed success");
  }

  /**
   * GitHub's {@code concurrency.queue}, which act's workflow schema doesn't know yet: the run runs
   * (hubstitute takes it out for act, and doesn't queue runs by concurrency group anyway).
   */
  @Test
  void concurrencyQueuesDontStopARun() throws Exception {
    commit(
        "main",
        ".github/workflows/queued.yml",
        """
        name: Queued
        on: workflow_dispatch
        concurrency:
          group: whole-${{ github.ref }}
          queue: max
        defaults:
          run:
            shell: sh
        jobs:
          first:
            runs-on: ubuntu-latest
            concurrency:
              group: first
              queue: max
            steps:
              - run: echo first ran
          only-queue:
            runs-on: ubuntu-latest
            concurrency:
              queue: max
            steps:
              - run: echo second ran
          flow:
            runs-on: ubuntu-latest
            concurrency: { group: flow }
            steps:
              - run: echo third ran
          by-name:
            runs-on: ubuntu-latest
            concurrency: by-name
            steps:
              - run: echo fourth ran
          without-queue:
            runs-on: ubuntu-latest
            concurrency:
              group: without-queue
              cancel-in-progress: false
            steps:
              - run: echo fifth ran
        """);

    long id = dispatched("queued.yml", "main");

    assertThat(completed(id).get("conclusion").asString()).isEqualTo("success");
    assertThat(jobs(id).valueStream().map(job -> job.get("conclusion").asString()))
        .containsExactly("success", "success", "success", "success", "success");
  }

  @Test
  void aFailingStepFailsItsJobAndTheRun() throws Exception {
    commit(
        "main",
        ".github/workflows/failing.yml",
        """
        name: Failing
        on: workflow_dispatch
        defaults:
          run:
            shell: sh
        jobs:
          build:
            runs-on: ubuntu-latest
            steps:
              - run: echo before
              - run: echo about to fail && exit 3
              - run: echo never
        """);

    long id = dispatched("failing.yml", "main");

    JsonNode run = completed(id);
    assertThat(run.get("conclusion").asString()).isEqualTo("failure");
    JsonNode job = jobs(id).get(0);
    assertThat(job.get("conclusion").asString()).isEqualTo("failure");
    assertThat(stepConclusions(job))
        .startsWith(
            "Set up job success", "echo before success", "echo about to fail && exit 3 failure")
        .contains("echo never skipped")
        .endsWith("Complete job success");

    // The log is a redirect away, and needs no credentials.
    Api.Response redirect = api().get(actions + "/jobs/" + job.get("id").asLong() + "/logs", owner);
    assertThat(redirect.status()).isEqualTo(302);
    String location = redirect.header("Location");
    Api.Response log = api().get(location.substring(location.indexOf("/_hubstitute/")));
    assertThat(log.status()).isEqualTo(200);
    assertThat(log.body()).contains("about to fail");
    // What the web UI does when it's on another origin: fetch follows the redirect there.
    Api.Response crossOrigin =
        api().get(location.substring(location.indexOf("/_hubstitute/")), "Origin", "null");
    assertThat(crossOrigin.header("Access-Control-Allow-Origin")).isEqualTo("*");
    assertThat(crossOrigin.body()).contains("about to fail");

    // The job's web page is its run's in the web UI, which shows a run's jobs together.
    String html = job.get("html_url").asString();
    assertThat(html).startsWith(baseUrl() + "/");
    Api.Response page = api().get(html.substring(baseUrl().length()));
    assertThat(page.status()).isEqualTo(302);
    assertThat(page.header("Location"))
        .isEqualTo(baseUrl() + "/_hubstitute/ui" + repo + "/actions/runs/" + id);
  }

  @Test
  void aCancelledRunEndsCancelled() throws Exception {
    commit(
        "main",
        ".github/workflows/slow.yml",
        """
        name: Slow
        on: workflow_dispatch
        defaults:
          run:
            shell: sh
        jobs:
          build:
            runs-on: ubuntu-latest
            steps:
              - run: sleep 300
        """);
    long id = dispatched("slow.yml", "main");
    await()
        .atMost(RUN_TIMEOUT)
        .until(() -> stepConclusions(jobsOrNone(id)).contains("sleep 300 null"));
    assertThat(run(id).get("status").asString()).isEqualTo("in_progress");

    Api.Response cancel = api().post(actions + "/runs/" + id + "/cancel", "{}", bearer(owner));

    assertThat(cancel.status()).as(cancel.body()).isEqualTo(202);
    JsonNode run = completed(id);
    assertThat(run.get("conclusion").asString()).isEqualTo("cancelled");
    JsonNode job = jobs(id).get(0);
    assertThat(job.get("status").asString()).isEqualTo("completed");
    assertThat(job.get("conclusion").asString()).isEqualTo("cancelled");
    // act reports what it stopped as failed: stopping made it fail, so it's cancelled.
    assertThat(stepConclusions(job)).contains("sleep 300 cancelled");
  }

  /**
   * A run that failed for want of a variable is re-run once it's set: the second attempt runs the
   * same commit with the variables as they are now, and each attempt keeps its jobs and logs.
   */
  @Test
  void aFailedRunIsReRunAndSucceeds() throws Exception {
    commit(
        "main",
        ".github/workflows/ready.yml",
        """
        name: Ready
        on: workflow_dispatch
        defaults:
          run:
            shell: sh
        jobs:
          check:
            runs-on: ubuntu-latest
            steps:
              - run: echo "attempt $GITHUB_RUN_ATTEMPT, ready=${{ vars.READY }}" && test "${{ vars.READY }}" = yes
        """);
    long id = dispatched("ready.yml", "main");
    assertThat(completed(id).get("conclusion").asString()).isEqualTo("failure");
    Api.Response variable =
        api()
            .post(
                repo + "/actions/variables", json("name", "READY", "value", "yes"), bearer(owner));
    assertThat(variable.status()).as(variable.body()).isEqualTo(201);

    Api.Response rerun = api().post(actions + "/runs/" + id + "/rerun", "{}", bearer(owner));

    assertThat(rerun.status()).as(rerun.body()).isEqualTo(201);
    JsonNode run =
        await()
            .atMost(RUN_TIMEOUT)
            .until(
                () -> run(id),
                r ->
                    r.get("run_attempt").asInt() == 2
                        && r.get("status").asString().equals("completed"));
    assertThat(run.get("conclusion").asString()).isEqualTo("success");

    JsonNode latest = jobs(id);
    assertThat(latest).hasSize(1);
    assertThat(latest.get(0).get("run_attempt").asInt()).isEqualTo(2);
    assertThat(latest.get(0).get("conclusion").asString()).isEqualTo("success");
    assertThat(log(latest.get(0))).contains("attempt 2, ready=yes");

    JsonNode first =
        api().get(actions + "/runs/" + id + "/attempts/1/jobs", owner).json().get("jobs");
    assertThat(first).hasSize(1);
    assertThat(first.get(0).get("run_attempt").asInt()).isEqualTo(1);
    assertThat(first.get(0).get("conclusion").asString()).isEqualTo("failure");
    assertThat(log(first.get(0))).contains("attempt 1, ready=");

    JsonNode all = api().get(actions + "/runs/" + id + "/jobs?filter=all", owner).json();
    assertThat(all.get("total_count").asInt()).isEqualTo(2);
    assertThat(
            api()
                .get(actions + "/runs/" + id + "/attempts/1", owner)
                .json()
                .get("conclusion")
                .asString())
        .isEqualTo("failure");
  }

  /** A job's log, through the redirect. */
  private String log(JsonNode job) {
    Api.Response redirect = api().get(actions + "/jobs/" + job.get("id").asLong() + "/logs", owner);
    assertThat(redirect.status()).isEqualTo(302);
    String location = redirect.header("Location");
    return api().get(location.substring(location.indexOf("/_hubstitute/"))).body();
  }

  /** {@code LOGIN/stand-in}, public, with a composite action tagged {@code v1}. */
  private void standIn() throws Exception {
    assertThat(api().post("/user/repos", json("name", "stand-in"), bearer(owner)).status())
        .isEqualTo(201);
    try (LocalGit action = LocalGit.init()) {
      action.commit("action.yml", STAND_IN, "Stand-in action");
      action.lightweightTag("v1");
      action.push(
          baseUrl() + "/" + login + "/stand-in.git",
          token(pat),
          "refs/heads/main:refs/heads/main",
          "refs/tags/v1:refs/tags/v1");
    }
  }

  /**
   * {@code LOGIN/pinned}: an action with a tag and no branch, as a mirror of only an action's
   * release tags is, used by its commit (as workflows pin actions). Returns the commit.
   */
  private String pinned() throws Exception {
    assertThat(api().post("/user/repos", json("name", "pinned"), bearer(owner)).status())
        .isEqualTo(201);
    try (LocalGit action = LocalGit.init()) {
      String commit =
          action.commit(
              "action.yml",
              """
              name: Pinned
              runs:
                using: composite
                steps:
                  - run: echo "pinned says hello"
                    shell: sh
              """,
              "Pinned action");
      action.annotatedTag("v1.0.0");
      action.push(
          baseUrl() + "/" + login + "/pinned.git", token(pat), "refs/tags/v1.0.0:refs/tags/v1.0.0");
      return commit;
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

  private JsonNode jobsOrNone(long id) {
    JsonNode jobs = jobs(id);
    return jobs.isEmpty() ? null : jobs.get(0);
  }

  private static List<String> stepConclusions(JsonNode job) {
    List<String> steps = new ArrayList<>();
    if (job != null) {
      for (JsonNode step : job.get("steps")) {
        steps.add(step.get("name").asString() + " " + step.get("conclusion").asString("null"));
      }
    }
    return steps;
  }

  private String text(java.io.InputStream in) throws java.io.IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    in.transferTo(out);
    return out.toString(StandardCharsets.UTF_8);
  }

  /** The run's logs, for a failure's message. */
  private String log(GHWorkflowRun run) throws java.io.IOException {
    StringBuilder log = new StringBuilder();
    for (GHWorkflowJob job : run.listJobs()) {
      log.append(job.downloadLogs(this::text));
    }
    return log.toString();
  }
}
