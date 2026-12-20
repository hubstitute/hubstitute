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
 * The {@code pull_request} trigger (DESIGN.md §8), in the main suite: runs stay {@code queued}.
 * Runs are for the pull request's merge commit, {@code refs/pull/N/merge}, which hubstitute keeps
 * up to date; their titles show parts of the payload.
 */
@DisabledIf(
    value = eu.vnagy.hubstitute.server.actions.act.ActTest.ENABLED,
    disabledReason = "runs stay queued only without an executor")
class PullRequestTriggersTest extends ActionsTestSupport {

  private static final String JOBS = "jobs:\n  noop:\n    runs-on: ubuntu-latest\n    steps: []\n";

  private static final String PAYLOAD =
      "run-name: \"${{ github.event.action }} #${{ github.event.number }}"
          + " head=${{ github.event.pull_request.head.sha }}"
          + " base=${{ github.event.pull_request.base.ref }}"
          + " ${{ github.event.before }}..${{ github.event.after }}\"\n";

  @Test
  void openingAndPushingRunTheMergeCommitsWorkflows() throws Exception {
    commit(
        "main",
        ".github/workflows/pr.yml",
        "name: PR\n" + PAYLOAD + "on:\n  pull_request:\n    branches: [main]\n" + JOBS);
    commit(
        "main",
        ".github/workflows/more.yml",
        "name: More\non:\n  pull_request:\n    types: [closed, edited, reopened]\n" + JOBS);
    String base = commit("main", "base.txt", "base\n");
    local.checkoutNewBranch("feature");
    String head = commit("feature", "feature.txt", "feature\n");
    assertThat(runs()).isEmpty();

    int number = open("feature", "main");

    JsonNode opened = only(runs());
    assertThat(opened.get("name").asString()).isEqualTo("PR");
    assertThat(opened.get("event").asString()).isEqualTo("pull_request");
    assertThat(opened.get("head_branch").asString()).isEqualTo("feature");
    assertThat(opened.get("head_sha").asString()).isEqualTo(head);
    assertThat(opened.get("display_title").asString())
        .startsWith("opened #" + number + " head=" + head + " base=main ");
    assertThat(opened.get("pull_requests")).hasSize(1);
    JsonNode pr = opened.get("pull_requests").get(0);
    assertThat(pr.get("number").asInt()).isEqualTo(number);
    assertThat(pr.get("head").get("ref").asString()).isEqualTo("feature");
    assertThat(pr.get("head").get("sha").asString()).isEqualTo(head);
    assertThat(pr.get("base").get("ref").asString()).isEqualTo("main");
    assertThat(pr.get("base").get("sha").asString()).isEqualTo(base);
    // The merge commit, and the head, under refs/pull.
    String merge = mergeCommit(number, base, head);
    assertThat(ref("pull/" + number + "/head")).isEqualTo(head);

    // Pushing the head: synchronize, and a new merge commit.
    String next = commit("feature", "feature.txt", "more\n");
    JsonNode synchronize = runs().get(0);
    assertThat(runs()).hasSize(2);
    assertThat(synchronize.get("head_sha").asString()).isEqualTo(next);
    assertThat(synchronize.get("display_title").asString())
        .isEqualTo("synchronize #%d head=%s base=main %s..%s".formatted(number, next, head, next));
    assertThat(mergeCommit(number, base, next)).isNotEqualTo(merge);

    // Pushing the base updates the merge commit, but triggers nothing.
    local.checkout("main");
    String moved = commit("main", "other.txt", "other\n");
    assertThat(runs()).hasSize(2);
    mergeCommit(number, moved, next);

    // Editing, closing and reopening: only the workflow that takes these types.
    String pull = repo + "/pulls/" + number;
    patch(pull, json("title", "A new title"));
    patch(pull, json("state", "closed"));
    patch(pull, json("state", "open"));
    // Closing through the Issues API too.
    assertThat(
            api()
                .patch(repo + "/issues/" + number, json("state", "closed"), bearer(owner))
                .status())
        .isEqualTo(200);
    List<String> titles = new ArrayList<>();
    runs()
        .forEach(run -> {
          if (run.get("name").asString().equals("More")) {
            titles.add(run.get("display_title").asString());
          }
        });
    assertThat(titles).hasSize(4);
    // And "PR" once more: reopened is one of its default types.
    assertThat(runs()).hasSize(7);
  }

  @Test
  void filtersAndConflictsKeepWorkflowsFromRunning() throws Exception {
    commit(
        "main",
        ".github/workflows/pr.yml",
        "name: PR\non:\n  pull_request:\n    branches: [main]\n    paths-ignore: ['docs/**']\n"
            + JOBS);
    commit("main", "shared.txt", "main\n");
    local.checkout("main");
    local.checkoutNewBranch("other");
    commit("other", "other.txt", "other\n");
    // Into another base: no run.
    local.checkoutNewBranch("into-other");
    commit("into-other", "x.txt", "x\n");
    open("into-other", "other");
    assertThat(runs()).isEmpty();

    // Only ignored paths: no run.
    local.checkout("main");
    local.checkoutNewBranch("docs");
    commit("docs", "docs/guide.md", "guide\n");
    open("docs", "main");
    assertThat(runs()).isEmpty();

    // A conflict: no merge commit, and no run, as on GitHub.
    local.checkout("main");
    local.checkoutNewBranch("conflicting");
    commit("conflicting", "shared.txt", "conflicting\n");
    local.checkout("main");
    commit("main", "shared.txt", "changed on main\n");
    int conflicting = open("conflicting", "main");
    assertThat(runs()).isEmpty();
    assertThat(api().get(repo + "/git/ref/pull/" + conflicting + "/merge", owner).status())
        .isEqualTo(404);
    assertThat(ref("pull/" + conflicting + "/head")).isNotNull();
  }

  /** The merge commit: base and head its parents. */
  private String mergeCommit(int number, String base, String head) {
    String merge = ref("pull/" + number + "/merge");
    JsonNode commit = api().get(repo + "/git/commits/" + merge, owner).json();
    List<String> parents = new ArrayList<>();
    commit.get("parents").forEach(parent -> parents.add(parent.get("sha").asString()));
    assertThat(parents).containsExactly(base, head);
    return merge;
  }

  private String ref(String name) {
    Api.Response response = api().get(repo + "/git/ref/" + name, owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json().get("object").get("sha").asString();
  }

  private int open(String head, String base) {
    Api.Response response =
        api().post(repo + "/pulls", json("title", head, "head", head, "base", base), bearer(owner));
    assertThat(response.status()).as(response.body()).isEqualTo(201);
    return response.json().get("number").asInt();
  }

  private void patch(String path, String body) {
    Api.Response response = api().patch(path, body, bearer(owner));
    assertThat(response.status()).as(response.body()).isEqualTo(200);
  }

  private JsonNode runs() {
    return api().get(actions + "/runs", owner).json().get("workflow_runs");
  }

  private static JsonNode only(JsonNode runs) {
    assertThat(runs).hasSize(1);
    return runs.get(0);
  }
}
