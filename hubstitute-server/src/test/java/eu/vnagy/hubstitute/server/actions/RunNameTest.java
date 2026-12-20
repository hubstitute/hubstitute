package eu.vnagy.hubstitute.server.actions;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIf;
import tools.jackson.databind.JsonNode;

/**
 * A run's {@code display_title}: the workflow's {@code run-name}, evaluated when the run is made,
 * or a default per event (DESIGN.md §8). In the main suite, where runs stay {@code queued}.
 */
@DisabledIf(
    value = eu.vnagy.hubstitute.server.actions.act.ActTest.ENABLED,
    disabledReason = "runs stay queued only without an executor")
class RunNameTest extends ActionsTestSupport {

  private static final String JOBS = "jobs:\n  noop:\n    runs-on: ubuntu-latest\n    steps: []\n";

  @Test
  void aDispatchedRunIsTitledByItsRunNameSoThatAClientFindsIt() throws Exception {
    commit(
        "main",
        ".github/workflows/deploy.yml",
        """
        name: Deploy
        run-name: Deploy ${{ inputs.service }} to ${{ inputs.environment }}
        on:
          workflow_dispatch:
            inputs:
              service:
                required: true
              environment:
                default: staging
        """
            + JOBS);

    long api = dispatchWith("deploy.yml", "{\"ref\":\"main\",\"inputs\":{\"service\":\"api\"}}");
    long web =
        dispatchWith(
            "deploy.yml",
            "{\"ref\":\"main\",\"inputs\":{\"service\":\"web\",\"environment\":\"prod\"}}");

    assertThat(run(api).get("display_title").asString()).isEqualTo("Deploy api to staging");
    assertThat(run(api).get("name").asString()).isEqualTo("Deploy");
    JsonNode runs = runs();
    JsonNode found = null;
    for (JsonNode run : runs) {
      if (run.get("display_title").asString().equals("Deploy web to prod")) {
        found = run;
      }
    }
    assertThat(found).isNotNull();
    assertThat(found.get("id").asLong()).isEqualTo(web);
  }

  @Test
  void theGithubContextAndMissingValues() throws Exception {
    commit(
        "main",
        ".github/workflows/ctx.yml",
        "run-name: >-\n"
            + "  ${{ github.event_name }} of ${{ github.workflow }} by ${{ github.actor }} on"
            + " ${{ github.ref_name }} (${{ github.ref }}, ${{ github.ref_type }})"
            + " in ${{ github.repository }}/${{ github.event.inputs.which }}"
            + " [${{ inputs.nope }}${{ github.event.nope.deeper }}] #${{ github.run_number }}\n"
            + "on:\n  workflow_dispatch:\n    inputs:\n      which:\n        default: x\n"
            + JOBS);

    long first = dispatchWith("ctx.yml", json("ref", "main"));
    long second = dispatchWith("ctx.yml", json("ref", "main"));

    String repository = login + "/example-repo";
    assertThat(run(first).get("display_title").asString())
        .isEqualTo(
            "workflow_dispatch of .github/workflows/ctx.yml by "
                + login
                + " on main (refs/heads/main, branch) in "
                + repository
                + "/x [] #1");
    assertThat(run(second).get("display_title").asString()).endsWith("#2");
  }

  @Test
  void operatorsLiteralsAndFunctions() throws Exception {
    commit(
        "main",
        ".github/workflows/expr.yml",
        "run-name: >-\n"
            + "  ${{ inputs.kind == 'RELEASE' && 'R' || 'other' }}"
            + "|${{ inputs.kind != 'release' }}"
            + "|${{ !inputs.missing }}"
            + "|${{ format('{0}-{1}-{{literal}}', inputs.kind, 42) }}"
            + "|${{ contains(inputs.kind, 'LEA') }}"
            + "|${{ startsWith(inputs.kind, 'Rel') }}"
            + "|${{ endsWith(inputs.kind, 'x') }}"
            + "|${{ toJSON('a\"b') }}"
            + "|${{ 1 == 1.0 }}|${{ '1' == 1 }}|${{ 0x10 }}|${{ 2 < 10 }}|${{ 1.50 }}"
            + "|${{ 2 <= 2 }}|${{ 'b' >= 'A' }}|${{ 'x' < 1 }}|${{ 3 > -1 }}|${{ GitHub.Event_Name }}"
            + "|${{ null }}${{ (false) }}"
            + "|${{ github['event_name'] }}"
            + "|${{ toJSON(github.event.inputs) }}\n"
            + "on:\n  workflow_dispatch:\n    inputs:\n      kind:\n        default: release\n"
            + JOBS);

    long id = dispatchWith("expr.yml", json("ref", "main"));

    // As on GitHub: string comparison ignores case, == converts to numbers, && and || give an
    // operand, and an interpolated null is empty.
    assertThat(run(id).get("display_title").asString())
        .isEqualTo(
            "R|false|true|release-42-{literal}|true|true|false|\"a\\\"b\"|true|true|16|true|1.5"
                + "|true|true|false|true|workflow_dispatch"
                + "|false|workflow_dispatch|{\n  \"kind\": \"release\"\n}");
  }

  /** Truthiness, coercions and {@code toJSON}'s escapes, as GitHub's docs describe them. */
  @Test
  void truthinessAndCoercions() throws Exception {
    commit(
        "main",
        ".github/workflows/coerce.yml",
        "run-name: >-\n"
            + "  ${{ 0 || 'zero' }}|${{ 1 && 'one' }}|${{ 0 && 'x' }}|${{ '' || 'empty' }}"
            + "|${{ github && 'object' }}|${{ !'x' }}|${{ true }}"
            + "|${{ null == 0 }}|${{ true == 1 }}|${{ '' == 0 }}|${{ null == null }}"
            + "|${{ github == github }}|${{ github == 1 }}|${{ github < 1 }}|${{ 1 < 'x' }}"
            + "|${{ 3 <= 2 }}|${{ 1 >= 2 }}|${{ 2 >= 2 }}|${{ 1 > 2 }}"
            + "|${{ inputs.kind.deeper }}${{ github.event.nope-x }}|${{ 'it''s' }}|${{ +1 }}"
            + "|${{ .5 }}|${{ -2 }}|${{ toJSON(inputs.kind) }}|${{ toJSON(true) }}"
            + "|${{ toJSON(1) }}|${{ toJSON(null) }}\n"
            + "on:\n  workflow_dispatch:\n    inputs:\n      kind:\n        default: x\n"
            + JOBS);

    long id =
        dispatchWith(
            "coerce.yml", "{\"ref\":\"main\",\"inputs\":{\"kind\":\"a\\\\b\\n\\r\\t\\u0001\"}}");

    assertThat(run(id).get("display_title").asString())
        .isEqualTo(
            "zero|one|0|empty|object|false|true|true|true|true|true|true|false|false|false"
                + "|false|false|true|false||it's|1|0.5|-2|\"a\\\\b\\n\\r\\t\\u0001\"|true|1"
                + "|null");
  }

  /** {@code toJSON} of objects and arrays: indented by two spaces, as on GitHub. */
  @Test
  void toJsonOfTheEvent() throws Exception {
    commit(
        "main",
        ".github/workflows/json.yml",
        "name: Json\n"
            + "run-name: '${{ toJSON(github.event.issue.labels) }}|${{ toJSON(github.event.issue.closed_at) }}"
            + "|${{ toJSON(github.event.changes) }}|${{ toJSON(github.event.issue.assignees) }}'\n"
            + "on: issues\n"
            + JOBS);

    Api.Response issue =
        api()
            .post(repo + "/issues", json("title", "t", "assignees", List.of(login)), bearer(owner));
    assertThat(issue.status()).as(issue.body()).isEqualTo(201);

    // An opened issue has no changes. Titles are cut at 1024 characters.
    String title = runs().get(0).get("display_title").asString();
    assertThat(title)
        .startsWith("[]|null|null|[\n  {\n    \"")
        .contains("\n    \"login\": \"" + login + "\",\n")
        .contains("\"id\": ")
        .hasSize(1024);

    commit(
        "main",
        ".github/workflows/empty.yml",
        "run-name: '${{ toJSON(inputs) }}'\non: workflow_dispatch\n" + JOBS);
    assertThat(run(dispatchWith("empty.yml", json("ref", "main"))).get("display_title").asString())
        .isEqualTo("{}");
  }

  /**
   * GitHub rejects a workflow whose {@code run-name} doesn't parse. hubstitute doesn't validate
   * workflows (the executor does): the run is titled by the workflow's name instead.
   */
  @Test
  void aRunNameThatDoesNotEvaluateGivesTheWorkflowsName() throws Exception {
    commit(
        "main",
        ".github/workflows/broken.yml",
        "name: Broken\nrun-name: Title ${{ inputs.a == }}\non: workflow_dispatch\n" + JOBS);
    commit(
        "main",
        ".github/workflows/unknown.yml",
        "name: Unknown\nrun-name: ${{ nosuchfunction(1) }}\non: workflow_dispatch\n" + JOBS);
    commit(
        "main",
        ".github/workflows/unclosed.yml",
        "name: Unclosed\nrun-name: Title ${{ 'a'\non: workflow_dispatch\n" + JOBS);

    assertThat(run(dispatchWith("broken.yml", json("ref", "main"))).get("display_title").asString())
        .isEqualTo("Broken");
    List<String> invalid =
        List.of(
            "${{ nope.x }}",
            "${{ _x }}",
            "${{ format() }}",
            "${{ contains() }}",
            "${{ contains('a') }}",
            "${{ format('{x}', 1) }}",
            "${{ format('{1}', 1) }}",
            "${{ format('{-1}', 1) }}",
            "${{ format('{', 1) }}",
            "${{ 'abc }}",
            "${{ 1x }}",
            "${{ - }}",
            "${{ github. }}",
            "${{ (1 }}",
            "${{ 1 2 }}");
    for (int i = 0; i < invalid.size(); i++) {
      local.commit(
          ".github/workflows/invalid" + i + ".yml",
          "name: Invalid "
              + i
              + "\nrun-name: \""
              + invalid.get(i)
              + "\"\non: workflow_dispatch\n"
              + JOBS,
          "Add invalid " + i);
    }
    push("main");
    for (int i = 0; i < invalid.size(); i++) {
      assertThat(
              run(dispatchWith("invalid" + i + ".yml", json("ref", "main")))
                  .get("display_title")
                  .asString())
          .as(invalid.get(i))
          .isEqualTo("Invalid " + i);
    }
    assertThat(
            run(dispatchWith("unknown.yml", json("ref", "main"))).get("display_title").asString())
        .isEqualTo("Unknown");
    assertThat(
            run(dispatchWith("unclosed.yml", json("ref", "main"))).get("display_title").asString())
        .isEqualTo("Unclosed");
  }

  /**
   * Without {@code run-name}, the title depends on the event: the workflow's name for a dispatch,
   * the issue's title for {@code issues} and {@code issue_comment}.
   */
  @Test
  void theDefaultTitlePerEvent() throws Exception {
    commit(
        "main",
        ".github/workflows/issues.yml",
        "name: Triage\non: [issues, issue_comment]\n" + JOBS);
    commit(
        "main",
        ".github/workflows/titled.yml",
        "name: Titled\nrun-name: 'Issue ${{ github.event.issue.number }}: ${{ github.event.action }}'"
            + "\non:\n  issues:\n    types: [opened]\n"
            + JOBS);
    commit("main", ".github/workflows/plain.yml", "name: Plain\non: workflow_dispatch\n" + JOBS);

    Api.Response issue = api().post(repo + "/issues", json("title", "Broken login"), bearer(owner));
    assertThat(issue.status()).as(issue.body()).isEqualTo(201);
    int number = issue.json().get("number").asInt();
    Api.Response comment =
        api().post(repo + "/issues/" + number + "/comments", json("body", "Me too"), bearer(owner));
    assertThat(comment.status()).as(comment.body()).isEqualTo(201);
    long plain = dispatchWith("plain.yml", json("ref", "main"));

    assertThat(titles(runs()))
        .containsExactlyInAnyOrder(
            "Broken login", "Broken login", "Issue " + number + ": opened", "Plain");
    assertThat(run(plain).get("display_title").asString()).isEqualTo("Plain");
  }

  private long dispatchWith(String workflow, String body) {
    Api.Response response = dispatch(workflow, body);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json().get("workflow_run_id").asLong();
  }

  private JsonNode runs() {
    Api.Response response = api().get(actions + "/runs", owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json().get("workflow_runs");
  }

  private static List<String> titles(JsonNode runs) {
    List<String> titles = new ArrayList<>();
    runs.forEach(run -> titles.add(run.get("display_title").asString()));
    return titles;
  }
}
