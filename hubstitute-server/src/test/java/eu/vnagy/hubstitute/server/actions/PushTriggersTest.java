package eu.vnagy.hubstitute.server.actions;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIf;
import tools.jackson.databind.JsonNode;

/**
 * The {@code push} trigger (DESIGN.md §8), in the main suite: runs stay {@code queued}, so what a
 * push triggered is what the runs list shows. Each workflow's {@code run-name} shows parts of its
 * event payload, so the runs' titles show what the payload had.
 */
@DisabledIf(
    value = eu.vnagy.hubstitute.server.actions.act.ActTest.ENABLED,
    disabledReason = "runs stay queued only without an executor")
class PushTriggersTest extends ActionsTestSupport {

  private static final String JOBS = "jobs:\n  noop:\n    runs-on: ubuntu-latest\n    steps: []\n";

  /** The payload, in a run's title. */
  private static final String PAYLOAD =
      "run-name: \"${{ github.event.ref }} ${{ github.event.before }}..${{ github.event.after }}"
          + " created=${{ github.event.created }} deleted=${{ github.event.deleted }}"
          + " forced=${{ github.event.forced }} pusher=${{ github.event.pusher.name }}"
          + " head=${{ github.event.head_commit.message }}"
          + " added=${{ toJSON(github.event.head_commit.added) }}"
          + " modified=${{ toJSON(github.event.head_commit.modified) }}\"\n";

  @Test
  void aPushRunsTheWorkflowsOfThePushedCommitWhoseFiltersMatch() throws Exception {
    String first =
        commit(
            "main",
            ".github/workflows/src.yml",
            "name: Src\n"
                + PAYLOAD
                + "on:\n  push:\n    branches: [main, 'releases/**']\n    paths: ['src/**']\n"
                + JOBS);
    commit("main", ".github/workflows/all.yml", "name: All\non: push\n" + JOBS);
    // The second push ran "All" (its own file); the first ran nothing, it touched no src/.
    assertThat(names(runs())).containsExactly("All");

    String src = commit("main", "src/app.txt", "app\n");
    JsonNode srcRuns = runs("Src");
    assertThat(srcRuns).hasSize(1);
    JsonNode run = srcRuns.get(0);
    assertThat(run.get("event").asString()).isEqualTo("push");
    assertThat(run.get("head_branch").asString()).isEqualTo("main");
    assertThat(run.get("head_sha").asString()).isEqualTo(src);
    assertThat(run.get("actor").get("login").asString()).isEqualTo(login);
    assertThat(run.get("display_title").asString())
        .startsWith("refs/heads/main ")
        .contains("..%s created=false deleted=false forced=false".formatted(src))
        .contains("pusher=" + login)
        .contains("head=Add src/app.txt")
        .contains("added=[\n  \"src/app.txt\"\n]")
        .contains("modified=[]");
    assertThat(first).isNotEmpty();

    // Filtered out by paths: only docs.
    commit("main", "docs/readme.md", "docs\n");
    assertThat(runs("Src")).hasSize(1);
    // Filtered out by branches.
    local.checkoutNewBranch("feature");
    commit("feature", "src/feature.txt", "feature\n");
    assertThat(runs("Src")).hasSize(1);
    // "All" ran for each push since it exists: its own, src, docs, feature.
    assertThat(runs("All")).hasSize(4);
    assertThat(runs("All").get(0).get("head_branch").asString()).isEqualTo("feature");
    // A pattern with **.
    local.checkoutNewBranch("releases/v1/rc");
    commit("releases/v1/rc", "src/release.txt", "release\n");
    assertThat(runs("Src")).hasSize(2);
    assertThat(runs("Src").get(0).get("display_title").asString()).contains("created=true");
  }

  /** A workflow file on a branch other than the default one runs for pushes to that branch. */
  @Test
  void theWorkflowComesFromThePushedCommit() throws Exception {
    commit("main", "README.md", "hello\n");
    local.checkoutNewBranch("feature");
    commit("feature", ".github/workflows/feature.yml", "name: Feature\non: push\n" + JOBS);

    assertThat(names(runs())).containsExactly("Feature");
    assertThat(runs().get(0).get("head_branch").asString()).isEqualTo("feature");
    // It's a workflow of the repository now, though the default branch hasn't it.
    JsonNode workflows = api().get(actions + "/workflows", owner).json().get("workflows");
    assertThat(workflows).hasSize(1);
  }

  @Test
  void tagFiltersAndBranchFiltersExcludeEachOther() throws Exception {
    commit(
        "main",
        ".github/workflows/tags.yml",
        "name: Tags\non:\n  push:\n    tags: ['v*', '!v*-rc']\n" + JOBS);
    commit(
        "main",
        ".github/workflows/branches.yml",
        "name: Branches\non:\n  push:\n    branches-ignore: [main]\n" + JOBS);
    assertThat(runs()).isEmpty();

    String sha = local.git().getRepository().resolve("HEAD").name();
    pushTag("v1.0");
    pushTag("v1.1-rc");
    pushTag("other");

    assertThat(names(runs())).containsExactly("Tags");
    JsonNode run = runs().get(0);
    assertThat(run.get("head_branch").asString()).isEqualTo("v1.0");
    assertThat(run.get("head_sha").asString()).isEqualTo(sha);
    // Deleting a tag or a branch runs nothing.
    local.push(url, eu.vnagy.hubstitute.server.testsupport.LocalGit.token(pat), ":refs/tags/v1.0");
    assertThat(runs()).hasSize(1);
  }

  /** Changes through the API push too: contents, refs, merges. */
  @Test
  void apiChangesArePushes() throws Exception {
    commit("main", ".github/workflows/all.yml", "name: All\n" + PAYLOAD + "on: push\n" + JOBS);
    assertThat(runs()).hasSize(1);

    // Contents.
    Api.Response put =
        api()
            .put(
                repo + "/contents/notes.txt",
                json(
                    "message",
                    "Add notes",
                    "content",
                    Base64.getEncoder().encodeToString("notes\n".getBytes())),
                bearer(owner));
    assertThat(put.status()).as(put.body()).isEqualTo(201);
    String added = put.json().get("commit").get("sha").asString();
    assertThat(runs()).hasSize(2);
    assertThat(runs().get(0).get("head_sha").asString()).isEqualTo(added);
    assertThat(runs().get(0).get("display_title").asString())
        .contains("head=Add notes")
        .contains("added=[\n  \"notes.txt\"\n]");

    // Refs: a new branch, then moving it back (a force push).
    String first = runs().get(1).get("head_sha").asString();
    assertThat(
            api()
                .post(
                    repo + "/git/refs", json("ref", "refs/heads/copy", "sha", added), bearer(owner))
                .status())
        .isEqualTo(201);
    assertThat(runs()).hasSize(3);
    assertThat(runs().get(0).get("head_branch").asString()).isEqualTo("copy");
    assertThat(
            api()
                .patch(
                    repo + "/git/refs/heads/copy", json("sha", first, "force", true), bearer(owner))
                .status())
        .isEqualTo(200);
    assertThat(runs()).hasSize(4);
    assertThat(runs().get(0).get("display_title").asString()).contains("forced=true");

    // A merge: the base branch moves.
    local.checkoutNewBranch("feature");
    commit("feature", "feature.txt", "feature\n");
    assertThat(runs()).hasSize(5);
    Api.Response pr =
        api()
            .post(
                repo + "/pulls",
                json("title", "Feature", "head", "feature", "base", "main"),
                bearer(owner));
    assertThat(pr.status()).as(pr.body()).isEqualTo(201);
    Api.Response merged =
        api().put(repo + "/pulls/1/merge", json("merge_method", "merge"), bearer(owner));
    assertThat(merged.status()).as(merged.body()).isEqualTo(200);
    assertThat(runs()).hasSize(6);
    assertThat(runs().get(0).get("head_branch").asString()).isEqualTo("main");
    assertThat(runs().get(0).get("head_sha").asString())
        .isEqualTo(merged.json().get("sha").asString());
  }

  private void pushTag(String tag) throws Exception {
    local.lightweightTag(tag);
    local.push(
        url,
        eu.vnagy.hubstitute.server.testsupport.LocalGit.token(pat),
        "refs/tags/" + tag + ":refs/tags/" + tag);
  }

  /** The repository's runs, newest first. */
  private JsonNode runs() {
    return api().get(actions + "/runs", owner).json().get("workflow_runs");
  }

  private JsonNode runs(String name) {
    List<JsonNode> named = new ArrayList<>();
    runs()
        .forEach(run -> {
          if (run.get("name").asString().equals(name)) {
            named.add(run);
          }
        });
    return tools.jackson.databind.json.JsonMapper.builder().build().valueToTree(named);
  }

  private static List<String> names(JsonNode runs) {
    List<String> names = new ArrayList<>();
    runs.forEach(run -> names.add(run.get("name").asString()));
    return names;
  }
}
