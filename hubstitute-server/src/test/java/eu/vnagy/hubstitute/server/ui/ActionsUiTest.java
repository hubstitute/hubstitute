package eu.vnagy.hubstitute.server.ui;

import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import eu.vnagy.hubstitute.server.actions.act.ActTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIf;
import tools.jackson.databind.JsonNode;

/** Without an executor (the main suite), runs stay queued: until they're cancelled. */
@DisabledIf(ActTest.ENABLED)
class ActionsUiTest extends UiTest {

  @Test
  void aUserAddsAWorkflowRunsItAndCancelsTheRun() {
    KeycloakUsers.User alice = KeycloakUsers.create("alice", false);
    String repo = "/repos/" + alice.username() + "/example-repo";
    api().post("/user/repos", json("name", "example-repo", "auto_init", true), bearer(alice));
    logIn(alice, repo.substring(1));

    link("Add a file").click();
    field("Path").fill(".github/workflows/ci.yml");
    field("Content")
        .fill(
            "name: CI\non: workflow_dispatch\njobs:\n  build:\n    runs-on: ubuntu-latest\n"
                + "    steps:\n      - run: echo hello\n");
    button("Commit").click();
    expect(field("File content")).containsText("workflow_dispatch");

    link("Actions").click();
    expect(page.getByText("No workflow runs yet.")).isVisible();
    field("Workflow")
        .selectOption(
            new com.microsoft.playwright.options.SelectOption()
                .setLabel("CI (.github/workflows/ci.yml)"));
    button("Run workflow").click();
    expect(page.getByRole(AriaRole.STATUS)).hasText("The run was started.");
    var runs = page.getByRole(AriaRole.LIST, new Page.GetByRoleOptions().setName("Workflow runs"));
    expect(runs).containsText("queued");

    runs.getByRole(
            AriaRole.LINK, new com.microsoft.playwright.Locator.GetByRoleOptions().setName("CI"))
        .click();
    expect(heading("CI CI #1")).isVisible();
    button("Cancel run").click();
    expect(page.getByText("cancelled").first()).isVisible();

    JsonNode run =
        api().get(repo + "/actions/runs", bearer(alice)).json().get("workflow_runs").get(0);
    assertThat(run.get("event").asString()).isEqualTo("workflow_dispatch");
    assertThat(run.get("conclusion").asString()).isEqualTo("cancelled");
    assertThat(run.get("actor").get("login").asString()).isEqualTo(alice.username());
  }

  @Test
  void anIssueShowsTheRunsItTriggered() {
    KeycloakUsers.User alice = KeycloakUsers.create("alice", false);
    String repo = "/repos/" + alice.username() + "/example-repo";
    api().post("/user/repos", json("name", "example-repo", "auto_init", true), bearer(alice));
    addWorkflow(
        repo,
        alice,
        "name: Triage\non: issues\njobs:\n  t:\n    runs-on: ubuntu-latest\n    steps: []\n");
    api().post(repo + "/issues", json("title", "Please triage"), bearer(alice));
    api().post(repo + "/issues", json("title", "Another"), bearer(alice));

    logIn(alice, repo.substring(1) + "/issues/1");

    var runs = page.getByRole(AriaRole.LIST, new Page.GetByRoleOptions().setName("Workflow runs"));
    expect(runs.getByRole(AriaRole.LISTITEM)).hasCount(1);
    expect(runs).containsText("queued");
    expect(runs).containsText("issues");
    runs.getByRole(AriaRole.LINK).click();
    expect(heading("Please triage Triage #1")).isVisible();
  }

  @Test
  void aCompletedRunIsReRunAndItsEarlierAttemptStaysVisible() {
    KeycloakUsers.User alice = KeycloakUsers.create("alice", false);
    String repo = "/repos/" + alice.username() + "/example-repo";
    api().post("/user/repos", json("name", "example-repo", "auto_init", true), bearer(alice));
    addWorkflow(
        repo,
        alice,
        "name: CI\non: workflow_dispatch\njobs:\n  t:\n    runs-on: ubuntu-latest\n    steps: []\n");
    long id =
        api()
            .post(repo + "/actions/workflows/ci.yml/dispatches", json("ref", "main"), bearer(alice))
            .json()
            .get("workflow_run_id")
            .asLong();
    api().post(repo + "/actions/runs/" + id + "/cancel", "{}", bearer(alice));

    logIn(alice, repo.substring(1) + "/actions/runs/" + id);
    expect(page.getByText("cancelled").first()).isVisible();
    button("Re-run all jobs").click();

    expect(page.getByText("Attempt #2")).isVisible();
    expect(page.getByText("queued").first()).isVisible();
    expect(button("Re-run all jobs")).not().isVisible();
    assertThat(
            api()
                .get(repo + "/actions/runs/" + id, bearer(alice))
                .json()
                .get("run_attempt")
                .asInt())
        .isEqualTo(2);

    field("Attempt").selectOption("1");
    expect(page.getByText("Attempt #1")).isVisible();
    expect(page.getByText("cancelled").first()).isVisible();
  }

  /** Commits a workflow file through the contents API. */
  private static void addWorkflow(String repo, KeycloakUsers.User user, String content) {
    String encoded =
        java.util.Base64.getEncoder()
            .encodeToString(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    assertThat(
            api()
                .put(
                    repo + "/contents/.github/workflows/ci.yml",
                    json("message", "Add a workflow", "content", encoded),
                    bearer(user))
                .status())
        .isEqualTo(201);
  }
}
