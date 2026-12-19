package eu.vnagy.hubstitute.server.pulls;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubErrorWithoutStatus;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * {@code PUT …/pulls/{number}/merge} and {@code GET …/pulls/{number}/merge}: merge, squash and
 * rebase, commit messages as the repository's settings say, and what refuses to merge.
 */
class PullRequestMergeTest extends PullRequestTestSupport {

  @Test
  void mergeResultAndState() throws Exception {
    String head = branch("feature", "f.txt", "f\n", "F");
    open("feature");
    assertThat(api().get(repo + "/pulls/1/merge", owner).status()).isEqualTo(404);

    Api.Response merged = merge(1, "{}");

    assertThat(merged.status()).as(merged.body()).isEqualTo(200);
    String sha = merged.json().get("sha").asString();
    assertThat(merged.json().get("merged").asBoolean()).isTrue();
    assertThat(merged.json().get("message").asString())
        .isEqualTo("Pull Request successfully merged");
    assertThat(branchSha("main")).isEqualTo(sha);
    Api.Response checked = api().get(repo + "/pulls/1/merge", owner);
    assertThat(checked.status()).isEqualTo(204);
    assertThat(checked.body()).isEmpty();
    JsonNode pr = get(1);
    assertThat(pr.get("merged").asBoolean()).isTrue();
    assertThat(pr.get("state").asString()).isEqualTo("closed");
    assertThat(pr.get("merged_at").isNull()).isFalse();
    assertThat(pr.get("merged_by").get("login").asString()).isEqualTo(login);
    assertThat(pr.get("head").get("sha").asString()).isEqualTo(head);
    assertThat(pr.get("base").get("sha").asString()).isEqualTo(initial);
    assertThat(pr.get("commits").asInt()).isEqualTo(1);
    JsonNode commit = api().get(repo + "/git/commits/" + sha, owner).json();
    assertThat(commit.get("parents")).hasSize(2);
    assertThat(commit.get("message").asString())
        .isEqualTo("Merge pull request #1 from " + login + "/example-repo/feature\n\nfeature");
    assertThat(commit.get("author").get("name").asString()).isEqualTo(login);
    JsonNode issue = api().get(repo + "/issues/1", owner).json();
    assertThat(issue.get("pull_request").get("merged_at").isNull()).isFalse();
    assertThat(api().get(repo, owner).json().get("pushed_at").isNull()).isFalse();
  }

  @Test
  void checkIfMergedHasNoBody() {
    Api.Response unknown = api().get(repo + "/pulls/7/merge", owner);
    assertThat(unknown.status()).isEqualTo(404);
    assertThat(unknown.body()).isEmpty();
    assertThat(api().get("/repos/" + login + "/nothing/pulls/1/merge", owner).status())
        .isEqualTo(404);
  }

  @Test
  void commitTitleAndMessage() throws Exception {
    branch("feature", "f.txt", "f\n", "F");
    open("feature");

    String sha =
        merge(
                1,
                json("commit_title", "Title", "commit_message", "Message", "merge_method", "merge"))
            .json()
            .get("sha")
            .asString();

    assertThat(message(sha)).isEqualTo("Title\n\nMessage");
  }

  /** The repository's {@code merge_commit_title} and {@code merge_commit_message}. */
  @Test
  void mergeCommitSettings() throws Exception {
    branch("one", "1.txt", "1\n", "One");
    open("one");
    api().patch(repo + "/pulls/1", json("body", "The body"), bearer(owner));
    settings("merge_commit_title", "PR_TITLE", "merge_commit_message", "PR_BODY");
    assertThat(message(sha(merge(1, "{}")))).isEqualTo("one (#1)\n\nThe body");

    local.checkout("main");
    branch("two", "2.txt", "2\n", "Two");
    open("two");
    settings("merge_commit_title", "MERGE_MESSAGE", "merge_commit_message", "BLANK");
    assertThat(message(sha(merge(2, "{}"))))
        .isEqualTo("Merge pull request #2 from " + login + "/example-repo/two");

    local.checkout("main");
    branch("three", "3.txt", "3\n", "Three");
    open("three");
    settings("merge_commit_title", "PR_TITLE", "merge_commit_message", "PR_BODY");
    assertThat(message(sha(merge(3, "{}")))).isEqualTo("three (#3)");
  }

  /**
   * A squash commit: on the base alone, by the pull request's author, with the commits' messages.
   */
  @Test
  void squashMessages() throws Exception {
    branch("one", "1.txt", "1\n", "One\n\nWith details");
    open("one");
    String sha = sha(merge(1, json("merge_method", "squash")));
    JsonNode commit = api().get(repo + "/git/commits/" + sha, owner).json();
    assertThat(commit.get("message").asString()).isEqualTo("One (#1)\n\nWith details");
    assertThat(commit.get("parents")).hasSize(1);
    assertThat(commit.get("parents").get(0).get("sha").asString()).isEqualTo(initial);

    local.checkout("main");
    branch("two", "2.txt", "2\n", "Two");
    open("two");
    settings("squash_merge_commit_title", "PR_TITLE", "squash_merge_commit_message", "PR_BODY");
    api().patch(repo + "/pulls/2", json("body", "Body"), bearer(owner));
    assertThat(message(sha(merge(2, json("merge_method", "squash")))))
        .isEqualTo("two (#2)\n\nBody");

    local.checkout("main");
    branch("three", "3.txt", "3\n", "Three");
    open("three");
    settings("squash_merge_commit_message", "BLANK");
    assertThat(message(sha(merge(3, json("merge_method", "squash"))))).isEqualTo("three (#3)");
  }

  /**
   * A rebase replays the head's commits onto the base, keeping their authors and messages, without
   * merge commits and without changes the base has already, as {@code git rebase} does.
   */
  @Test
  void rebaseSkipsMergesAndAppliedChanges() throws Exception {
    local.checkoutNewBranch("side");
    local.commit("side.txt", "side\n", "Side");
    local.checkout("main");
    branch("feature", "f.txt", "f\n", "F");
    local
        .git()
        .merge()
        .include(local.git().getRepository().resolve("side"))
        .setMessage("Merge side")
        .call();
    local.commit("same.txt", "same\n", "Same change");
    push("feature");
    local.checkout("main");
    local.commit("same.txt", "same\n", "Same change on main");
    push("main");
    open("feature");

    String sha = sha(merge(1, json("merge_method", "rebase")));

    List<String> messages =
        api()
            .get(repo + "/compare/" + initial + "..." + sha, owner)
            .json()
            .get("commits")
            .valueStream()
            .map(c -> c.get("commit").get("message").asString())
            .toList();
    // F and Side are siblings: either may come first.
    assertThat(messages.getFirst()).isEqualTo("Same change on main");
    assertThat(messages.subList(1, messages.size())).containsExactlyInAnyOrder("F", "Side");
  }

  @Test
  void rebaseConflicts() throws Exception {
    branch("feature", "README.md", "# Feature\n", "Change");
    local.commit("README.md", "# Feature\nMore\n", "More");
    push("feature");
    local.checkout("main");
    local.commit("README.md", "# Main\n", "Elsewhere");
    push("main");
    open("feature");

    JsonNode pr = get(1);
    assertThat(pr.get("mergeable").asBoolean()).isFalse();
    assertThat(pr.get("rebaseable").asBoolean()).isFalse();
    assertGitHubErrorWithoutStatus(
        merge(1, json("merge_method", "rebase")), 405, "Pull Request is not mergeable");
    assertGitHubErrorWithoutStatus(
        merge(1, json("merge_method", "squash")), 405, "Pull Request is not mergeable");
  }

  /** As {@code git rebase}: a commit that changes nothing on the base any more is left out. */
  @Test
  void rebaseOfAppliedChangesOnly() throws Exception {
    branch("feature", "same.txt", "same\n", "Same");
    local.checkout("main");
    local.commit("same.txt", "same\n", "Same, on main");
    push("main");
    String main = branchSha("main");
    open("feature");

    assertThat(sha(merge(1, json("merge_method", "rebase")))).isEqualTo(main);
  }

  @Test
  void refusals() throws Exception {
    String head = branch("feature", "f.txt", "f\n", "F");
    open("feature");

    assertGitHubErrorWithoutStatus(
        merge(1, json("sha", initial)),
        409,
        "Head branch was modified. Review and try the merge again.");
    assertValidationFailed(
        merge(1, json("merge_method", "fast-forward")), "PullRequest", "merge_method", "invalid");
    assertValidationFailed(merge(1, json("sha", 1)), "PullRequest", "sha", "invalid");
    assertGitHubError(merge(1, "[]"), 400, "Problems parsing JSON");

    settings("allow_merge_commit", false, "allow_squash_merge", false, "allow_rebase_merge", true);
    assertGitHubErrorWithoutStatus(
        merge(1, "{}"), 405, "Merge commits are not allowed on this repository.");
    assertGitHubErrorWithoutStatus(
        merge(1, json("merge_method", "squash")),
        405,
        "Squash merges are not allowed on this repository.");
    settings("allow_merge_commit", true, "allow_rebase_merge", false);
    assertGitHubErrorWithoutStatus(
        merge(1, json("merge_method", "rebase")),
        405,
        "Rebase merges are not allowed on this repository.");

    api().patch(repo + "/pulls/1", json("state", "closed"), bearer(owner));
    assertGitHubErrorWithoutStatus(merge(1, "{}"), 405, "Pull Request is not mergeable");
    api().patch(repo + "/pulls/1", json("state", "open"), bearer(owner));
    assertThat(merge(1, json("sha", head)).status()).isEqualTo(200);
    assertGitHubErrorWithoutStatus(merge(1, "{}"), 405, "Pull Request is not mergeable");
    assertGitHubError(merge(2, "{}"), 404, "Not Found");
  }

  @Test
  void draftsDontMerge() throws Exception {
    branch("feature", "f.txt", "f\n", "F");
    create("feature", "main", "title", "WIP", "draft", true);

    assertGitHubErrorWithoutStatus(merge(1, "{}"), 405, "Pull Request is still a draft");
  }

  @Test
  void goneBranchesDontMerge() throws Exception {
    branch("feature", "f.txt", "f\n", "F");
    open("feature");
    api().delete(repo + "/git/refs/heads/feature", bearer(owner));

    assertGitHubErrorWithoutStatus(merge(1, "{}"), 405, "Pull Request is not mergeable");
  }

  /** Without a body, a merge with the default message, as {@code hub4j} sends none sometimes. */
  @Test
  void withoutBody() throws Exception {
    branch("feature", "f.txt", "f\n", "F");
    open("feature");

    assertThat(api().send("PUT", repo + "/pulls/1/merge", bearer(owner)).status()).isEqualTo(200);
  }

  /**
   * {@code delete_branch_on_merge}: the head branch goes, unless an open pull request goes into it,
   * or it's the default branch.
   */
  @Test
  void deleteBranchOnMerge() throws Exception {
    settings("delete_branch_on_merge", true);
    branch("feature", "f.txt", "f\n", "F");
    branch("stacked", "s.txt", "s\n", "S");
    local.checkout("main");
    branch("develop", "d.txt", "d\n", "D");
    open("feature");
    assertThat(create("stacked", "feature", "title", "Stacked").status()).isEqualTo(201);
    open("develop");

    merge(3, "{}");
    assertThat(branch("develop")).isEqualTo(404);
    merge(1, "{}");
    assertThat(branch("feature")).isEqualTo(200);
    assertThat(create("main", "stacked", "title", "Back").status()).isEqualTo(201);
    api().patch(repo + "/pulls/2", json("state", "closed"), bearer(owner));
    merge(4, "{}");
    assertThat(branch("main")).isEqualTo(200);
  }

  @Test
  void access() throws Exception {
    branch("feature", "f.txt", "f\n", "F");
    open("feature");
    Token stranger = bootstrap.loggedInUser("stranger");

    assertGitHubError(
        api().put(repo + "/pulls/1/merge", "{}", bearer(stranger)),
        403,
        "Must have push access to Repository.");
    assertGitHubError(api().put(repo + "/pulls/1/merge", "{}"), 401, "Requires authentication");
    assertThat(api().get(repo + "/pulls/1/merge").status()).isEqualTo(404);
  }

  private Api.Response merge(int number, String body) {
    return api().put(repo + "/pulls/" + number + "/merge", body, bearer(owner));
  }

  private void settings(Object... namesAndValues) {
    Api.Response response = api().patch(repo, json(namesAndValues), bearer(owner));
    assertThat(response.status()).as(response.body()).isEqualTo(200);
  }

  private static String sha(Api.Response merged) {
    assertThat(merged.status()).as(merged.body()).isEqualTo(200);
    return merged.json().get("sha").asString();
  }

  private String message(String sha) {
    return api().get(repo + "/git/commits/" + sha, owner).json().get("message").asString();
  }

  private String branchSha(String name) {
    return api().get(repo + "/branches/" + name, owner).json().get("commit").get("sha").asString();
  }

  private int branch(String name) {
    return api().get(repo + "/branches/" + name, owner).status();
  }
}
