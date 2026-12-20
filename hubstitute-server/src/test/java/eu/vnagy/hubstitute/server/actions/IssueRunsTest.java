package eu.vnagy.hubstitute.server.actions;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIf;
import tools.jackson.databind.JsonNode;

/**
 * The runs an issue or pull request triggered (DESIGN.md §9, "Web UI"): hubstitute's own endpoint,
 * as GitHub's API has no way to ask. It answers like {@code GET …/actions/runs}.
 */
@DisabledIf(
    value = eu.vnagy.hubstitute.server.actions.act.ActTest.ENABLED,
    disabledReason = "runs stay queued only without an executor")
class IssueRunsTest extends ActionsTestSupport {

  private static final String JOBS = "jobs:\n  noop:\n    runs-on: ubuntu-latest\n    steps: []\n";

  @Test
  void anIssueHasTheRunsItsEventsTriggeredNewestFirst() throws Exception {
    workflow("issues.yml", "name: Issues\non: issues\n");
    workflow("comments.yml", "name: Comments\non: issue_comment\n");
    workflow("dispatch.yml", "name: Dispatch\non: workflow_dispatch\n");
    int first = open("First");
    int second = open("Second");
    comment(first, "A comment");
    dispatched("dispatch.yml", "main");

    Api.Response response = api().get(runsOf(first), owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    assertThat(response.json().get("total_count").asInt()).isEqualTo(2);
    JsonNode runs = response.json().get("workflow_runs");
    assertThat(list(runs, "name")).containsExactly("Comments", "Issues");
    assertThat(list(runs, "event")).containsExactly("issue_comment", "issues");
    // As the run's own endpoint has it.
    JsonNode newest = runs.get(0);
    assertThat(newest).isEqualTo(run(newest.get("id").asLong()));

    assertThat(list(api().get(runsOf(second), owner).json().get("workflow_runs"), "name"))
        .containsExactly("Issues");

    // Paginated, as GitHub's lists are.
    Api.Response page = api().get(runsOf(first) + "?per_page=1&page=2", owner);
    assertThat(page.json().get("total_count").asInt()).isEqualTo(2);
    assertThat(list(page.json().get("workflow_runs"), "name")).containsExactly("Issues");
    assertThat(page.header("Link")).contains("rel=\"prev\"");
  }

  @Test
  void aPullRequestHasItsPullRequestAndCommentRuns() throws Exception {
    workflow("pulls.yml", "name: Pulls\non: pull_request\n");
    workflow("comments.yml", "name: Comments\non: issue_comment\n");
    local.checkoutNewBranch("feature");
    commit("feature", "feature.txt", "a feature\n");
    Api.Response pull =
        api()
            .post(
                repo + "/pulls",
                json("title", "A feature", "head", "feature", "base", "main"),
                bearer(owner));
    assertThat(pull.status()).as(pull.body()).isEqualTo(201);
    int number = pull.json().get("number").asInt();
    comment(number, "On the pull request");

    JsonNode runs = api().get(runsOf(number), owner).json().get("workflow_runs");

    assertThat(list(runs, "event")).containsExactly("issue_comment", "pull_request");
  }

  @Test
  void onlyWhoCanReadTheRepositorySeesTheRuns() throws Exception {
    workflow("issues.yml", "name: Issues\non: issues\n");
    int number = open("Private");
    assertThat(api().patch(repo, json("private", true), bearer(owner)).status()).isEqualTo(200);
    Token stranger = bootstrap.loggedInUser("stranger");

    assertThat(api().get(runsOf(number), stranger).status()).isEqualTo(404);
    assertThat(api().get(runsOf(number)).status()).isEqualTo(404);
    assertThat(api().get(runsOf(number), owner).json().get("total_count").asInt()).isEqualTo(1);
  }

  @Test
  void unknownIssuesAreNotFound() throws Exception {
    workflow("issues.yml", "name: Issues\non: issues\n");
    open("Only one");

    assertThat(api().get(runsOf(2), owner).status()).isEqualTo(404);
    assertThat(api().get(issueRunsPath("abc"), owner).status()).isEqualTo(404);
    assertThat(api().get(issueRunsPath("0"), owner).status()).isEqualTo(404);
    assertThat(api().get(issueRunsPath("4294967297"), owner).status()).isEqualTo(404);
    assertThat(api().get("/_hubstitute/ui/api/repos/nobody/nothing/issues/1/runs", owner).status())
        .isEqualTo(404);
  }

  /** hubstitute's endpoint for an issue's runs. */
  private String runsOf(int number) {
    return issueRunsPath(String.valueOf(number));
  }

  private String issueRunsPath(String number) {
    return "/_hubstitute/ui/api" + repo + "/issues/" + number + "/runs";
  }

  private String workflow(String file, String on) throws Exception {
    return commit("main", ".github/workflows/" + file, on + JOBS);
  }

  private int open(String title) {
    Api.Response created = api().post(repo + "/issues", json("title", title), bearer(owner));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    return created.json().get("number").asInt();
  }

  private void comment(int number, String body) {
    Api.Response created =
        api().post(repo + "/issues/" + number + "/comments", json("body", body), bearer(owner));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
  }

  private static List<String> list(JsonNode runs, String field) {
    List<String> values = new ArrayList<>();
    runs.forEach(run -> values.add(run.get(field).asString()));
    return values;
  }
}
