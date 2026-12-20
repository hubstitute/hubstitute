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
 * The {@code issues} and {@code issue_comment} triggers (DESIGN.md §8), in the main suite: runs
 * stay {@code queued}, so what an event triggered is what the runs list shows. executor-act's suite
 * checks the payload a run gets.
 */
@DisabledIf(
    value = eu.vnagy.hubstitute.server.actions.act.ActTest.ENABLED,
    disabledReason = "runs stay queued only without an executor")
class IssueTriggersTest extends ActionsTestSupport {

  private static final String JOBS = "jobs:\n  noop:\n    runs-on: ubuntu-latest\n    steps: []\n";

  @Test
  void openingAnIssueRunsTheWorkflowsOfTheDefaultBranchThatTakeIt() throws Exception {
    workflow("opened.yml", "name: Opened\non:\n  issues:\n    types: [opened]\n");
    workflow("any.yml", "name: Any issue event\non: issues\n");
    workflow("listed.yml", "name: Listed\non: [pull_request, issues]\n");
    workflow("closed.yml", "name: Closed\non:\n  issues:\n    types: closed\n");
    workflow("comments.yml", "name: Comments\non: issue_comment\n");
    String head = workflow("dispatch.yml", "name: Dispatch\non: workflow_dispatch\n");
    // A workflow on another branch doesn't count: the default branch's do.
    local.checkoutNewBranch("other");
    commit("other", ".github/workflows/other.yml", "on: issues\n" + JOBS);

    open("Hello");

    JsonNode runs = runs();
    assertThat(names(runs)).containsExactlyInAnyOrder("Opened", "Any issue event", "Listed");
    for (JsonNode run : runs) {
      assertThat(run.get("event").asString()).isEqualTo("issues");
      assertThat(run.get("head_branch").asString()).isEqualTo("main");
      assertThat(run.get("head_sha").asString()).isEqualTo(head);
      assertThat(run.get("actor").get("login").asString()).isEqualTo(login);
      assertThat(run.get("status").asString()).isEqualTo("queued");
    }
    Api.Response filtered = api().get(actions + "/runs?event=issues", owner);
    assertThat(filtered.json().get("total_count").asInt()).isEqualTo(3);
  }

  @Test
  void eachActivityTypeTriggersTheWorkflowsThatListIt() throws Exception {
    workflow(
        "types.yml",
        "name: Types\non:\n  issues:\n    types: [edited, closed, reopened]\n"
            + "  issue_comment:\n    types: [created, edited, deleted]\n");
    int number = open("First title");
    String issue = repo + "/issues/" + number;
    assertThat(runs()).isEmpty();

    patch(issue, json("title", "Second title"));
    patch(issue, json("body", "A body"));
    patch(issue, json("state", "closed"));
    patch(issue, json("state", "open"));
    // Changing nothing is no edit.
    patch(issue, json("title", "Second title"));
    long comment = comment(number, "A comment");
    assertThat(
            api()
                .patch(repo + "/issues/comments/" + comment, json("body", "Edited"), bearer(owner))
                .status())
        .isEqualTo(200);
    assertThat(
            api()
                .patch(repo + "/issues/comments/" + comment, json("body", "Edited"), bearer(owner))
                .status())
        .isEqualTo(200);
    assertThat(api().delete(repo + "/issues/comments/" + comment, bearer(owner)).status())
        .isEqualTo(204);

    assertThat(events(runs()))
        .containsExactlyInAnyOrder(
            "issues",
            "issues",
            "issues",
            "issues",
            "issue_comment",
            "issue_comment",
            "issue_comment");
  }

  @Test
  void aChangeOfTitleAndStateIsAnEditAndAClose() throws Exception {
    workflow("edited.yml", "name: Edited\non:\n  issues:\n    types: [edited]\n");
    workflow("closed.yml", "name: Closed\non:\n  issues:\n    types: [closed]\n");
    int number = open("Title");

    patch(repo + "/issues/" + number, json("title", "New title", "state", "closed"));

    assertThat(names(runs())).containsExactlyInAnyOrder("Edited", "Closed");
  }

  @Test
  void pullRequestsTriggerIssueCommentsButNoIssueEvents() throws Exception {
    workflow("issues.yml", "name: Issues\non: issues\n");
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

    patch(repo + "/issues/" + number, json("title", "Renamed", "state", "closed"));
    comment(number, "On the pull request");

    assertThat(names(runs())).containsExactly("Comments");
  }

  /**
   * Each label added is a {@code labeled} event and each removed an {@code unlabeled} one, with the
   * label in the payload; changing an issue's labels through its update request counts too.
   */
  @Test
  void labelsAreLabeledAndUnlabeledEvents() throws Exception {
    workflow(
        "labels.yml",
        "name: Labels\nrun-name: '${{ github.event.action }} ${{ github.event.label.name }}'\n"
            + "on:\n  issues:\n    types: [labeled, unlabeled]\n");
    int number = open("Labelled");
    String labels = repo + "/issues/" + number + "/labels";

    assertThat(api().post(labels, json("labels", List.of("a", "b")), bearer(owner)).status())
        .isEqualTo(200);
    // Adding one it has is no event.
    assertThat(api().post(labels, json("labels", List.of("a")), bearer(owner)).status())
        .isEqualTo(200);
    assertThat(api().put(labels, json("labels", List.of("b", "c")), bearer(owner)).status())
        .isEqualTo(200);
    assertThat(api().delete(labels + "/b", bearer(owner)).status()).isEqualTo(200);
    patch(repo + "/issues/" + number, json("labels", List.of("d")));
    assertThat(api().delete(labels, bearer(owner)).status()).isEqualTo(204);

    List<String> titles = new ArrayList<>();
    runs().forEach(run -> titles.add(run.get("display_title").asString()));
    assertThat(titles)
        .containsExactlyInAnyOrder(
            "labeled a",
            "labeled b",
            "unlabeled a",
            "labeled c",
            "unlabeled b",
            "unlabeled c",
            "labeled d",
            "unlabeled d");
  }

  @Test
  void anIssueInARepositoryWithoutCommitsTriggersNothing() {
    open("Nothing to run");

    assertThat(runs()).isEmpty();
  }

  @Test
  void anotherUsersIssueRunsAsThem() throws Exception {
    String head = workflow("any.yml", "name: Any\non: issues\n");
    Token other = bootstrap.loggedInUser("other");

    Api.Response created = api().post(repo + "/issues", json("title", "Hi"), bearer(other));

    assertThat(created.status()).as(created.body()).isEqualTo(201);
    JsonNode run = runs().get(0);
    assertThat(run.get("actor").get("login").asString()).isEqualTo(bootstrap.login(other));
    assertThat(run.get("head_sha").asString()).isEqualTo(head);
  }

  private String workflow(String file, String on) throws Exception {
    return commit("main", ".github/workflows/" + file, on + JOBS);
  }

  private int open(String title) {
    Api.Response created = api().post(repo + "/issues", json("title", title), bearer(owner));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    return created.json().get("number").asInt();
  }

  private long comment(int number, String body) {
    Api.Response created =
        api().post(repo + "/issues/" + number + "/comments", json("body", body), bearer(owner));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    return created.json().get("id").asLong();
  }

  private void patch(String path, String body) {
    Api.Response response = api().patch(path, body, bearer(owner));
    assertThat(response.status()).as(response.body()).isEqualTo(200);
  }

  private JsonNode runs() {
    Api.Response response = api().get(actions + "/runs", owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json().get("workflow_runs");
  }

  private static List<String> names(JsonNode runs) {
    List<String> names = new ArrayList<>();
    runs.forEach(run -> names.add(run.get("name").asString()));
    return names;
  }

  private static List<String> events(JsonNode runs) {
    List<String> events = new ArrayList<>();
    runs.forEach(run -> events.add(run.get("event").asString()));
    return events;
  }
}
