package eu.vnagy.hubstitute.server.pulls;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Token;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Pull requests: create, get, update, and how they are issues too. */
class PullRequestsTest extends PullRequestTestSupport {

  @Test
  void thePullRequestRepresentation() throws Exception {
    String head = branch("feature", "feature.txt", "one\ntwo\n", "Add feature");

    Api.Response created =
        create("feature", "main", "title", "Add feature", "body", "Adds it", "draft", false);

    assertThat(created.status()).isEqualTo(201);
    String self = baseUrl() + repo + "/pulls/1";
    String html = baseUrl() + "/" + login + "/example-repo/pull/1";
    assertThat(created.header("Location")).isEqualTo(self);
    JsonNode pr = created.json();
    assertThat(pr.get("number").asInt()).isEqualTo(1);
    assertThat(pr.get("state").asString()).isEqualTo("open");
    assertThat(pr.get("title").asString()).isEqualTo("Add feature");
    assertThat(pr.get("body").asString()).isEqualTo("Adds it");
    assertThat(pr.get("user").get("login").asString()).isEqualTo(login);
    assertThat(pr.get("author_association").asString()).isEqualTo("OWNER");
    assertThat(pr.get("url").asString()).isEqualTo(self);
    assertThat(pr.get("html_url").asString()).isEqualTo(html);
    assertThat(pr.get("diff_url").asString()).isEqualTo(html + ".diff");
    assertThat(pr.get("issue_url").asString()).isEqualTo(baseUrl() + repo + "/issues/1");
    assertThat(pr.get("statuses_url").asString()).isEqualTo(baseUrl() + repo + "/statuses/" + head);
    assertThat(pr.get("_links").get("self").get("href").asString()).isEqualTo(self);
    assertThat(pr.get("head").get("ref").asString()).isEqualTo("feature");
    assertThat(pr.get("head").get("label").asString()).isEqualTo(login + ":feature");
    assertThat(pr.get("head").get("sha").asString()).isEqualTo(head);
    assertThat(pr.get("head").get("repo").get("full_name").asString())
        .isEqualTo(login + "/example-repo");
    assertThat(pr.get("base").get("ref").asString()).isEqualTo("main");
    assertThat(pr.get("base").get("sha").asString()).isEqualTo(initial);
    assertThat(pr.get("merged").asBoolean()).isFalse();
    assertThat(pr.get("mergeable").asBoolean()).isTrue();
    assertThat(pr.get("rebaseable").asBoolean()).isTrue();
    assertThat(pr.get("mergeable_state").asString()).isEqualTo("clean");
    assertThat(pr.get("merged_by").isNull()).isTrue();
    assertThat(pr.get("merged_at").isNull()).isTrue();
    assertThat(pr.get("draft").asBoolean()).isFalse();
    assertThat(pr.get("maintainer_can_modify").asBoolean()).isFalse();
    assertThat(pr.get("commits").asInt()).isEqualTo(1);
    assertThat(pr.get("additions").asInt()).isEqualTo(2);
    assertThat(pr.get("deletions").asInt()).isZero();
    assertThat(pr.get("changed_files").asInt()).isEqualTo(1);
    assertThat(pr.get("comments").asInt()).isZero();
    assertThat(pr.get("labels")).isEmpty();
    assertThat(pr.get("requested_reviewers")).isEmpty();
    assertThat(get(1).get("id").asLong()).isEqualTo(pr.get("id").asLong());
  }

  /** Every pull request is an issue: same number, listed with issues, linked to the pull. */
  @Test
  void pullRequestsAreIssues() throws Exception {
    api().post(repo + "/issues", json("title", "An issue"), bearer(owner));
    branch("feature", "f.txt", "f\n", "F");
    open("feature");

    JsonNode issue = api().get(repo + "/issues/2", owner).json();

    assertThat(issue.get("title").asString()).isEqualTo("feature");
    assertThat(issue.get("html_url").asString())
        .isEqualTo(baseUrl() + "/" + login + "/example-repo/pull/2");
    assertThat(issue.get("pull_request").get("url").asString())
        .isEqualTo(baseUrl() + repo + "/pulls/2");
    assertThat(issue.get("pull_request").has("merged_at")).isFalse();
    assertThat(issue.get("draft").asBoolean()).isFalse();
    assertThat(api().get(repo + "/issues", owner).json()).hasSize(2);
    assertThat(api().get(repo, owner).json().get("open_issues_count").asInt()).isEqualTo(2);
    api().post(repo + "/issues/2/comments", json("body", "Looks good"), bearer(owner));
    assertThat(get(2).get("comments").asInt()).isEqualTo(1);
    assertGitHubError(api().get(repo + "/pulls/1", owner), 404, "Not Found");
  }

  /** Closing and reopening through the Issues API is closing and reopening the pull request. */
  @Test
  void stateThroughTheIssuesApi() throws Exception {
    branch("feature", "f.txt", "f\n", "F");
    open("feature");

    api().patch(repo + "/issues/1", json("state", "closed"), bearer(owner));
    assertThat(get(1).get("state").asString()).isEqualTo("closed");
    assertThat(api().get(repo + "/issues/1", owner).json().get("state_reason").isNull()).isTrue();

    api().patch(repo + "/issues/1", json("state", "open"), bearer(owner));
    assertThat(get(1).get("state").asString()).isEqualTo("open");

    api().put(repo + "/pulls/1/merge", "{}", bearer(owner));
    assertCustom(
        api().patch(repo + "/issues/1", json("state", "open"), bearer(owner)),
        "Cannot reopen a merged pull request.");
  }

  @Test
  void headForms() throws Exception {
    branch("feature", "f.txt", "f\n", "F");

    assertThat(create(login.toUpperCase() + ":feature", "main", "title", "t").status())
        .isEqualTo(201);
    api().patch(repo + "/pulls/1", json("state", "closed"), bearer(owner));
    assertThat(create("feature", "main", "title", "t", "head_repo", "EXAMPLE-REPO").status())
        .isEqualTo(201);
    assertValidationFailed(
        create("someone:feature", "main", "title", "t"), "PullRequest", "head", "invalid");
    assertValidationFailed(
        create("feature", "main", "title", "t", "head_repo", "other"),
        "PullRequest",
        "head_repo",
        "invalid");
  }

  @Test
  void invalidCreates() throws Exception {
    branch("feature", "f.txt", "f\n", "F");
    open("feature");

    assertValidationFailed(
        api().post(repo + "/pulls", json("base", "main", "title", "t"), bearer(owner)),
        "PullRequest",
        "head",
        "missing_field");
    assertValidationFailed(
        api().post(repo + "/pulls", json("head", "feature", "title", "t"), bearer(owner)),
        "PullRequest",
        "base",
        "missing_field");
    assertValidationFailed(create("feature", "main"), "PullRequest", "title", "missing_field");
    assertValidationFailed(
        create("feature", "main", "title", " "), "PullRequest", "title", "missing_field");
    assertValidationFailed(
        create("feature", "main", "title", null), "PullRequest", "title", "missing_field");
    assertValidationFailed(
        create("feature", "main", "title", 1), "PullRequest", "title", "invalid");
    assertValidationFailed(
        create("feature", "main", "title", "x".repeat(257)), "PullRequest", "title", "invalid");
    assertValidationFailed(
        create("feature", "main", "title", "t", "body", 1), "PullRequest", "body", "invalid");
    assertValidationFailed(
        create("feature", "main", "title", "t", "draft", "yes"), "PullRequest", "draft", "invalid");
    assertValidationFailed(
        create("feature", "main", "title", "t", "issue", "1"), "PullRequest", "issue", "invalid");
    assertValidationFailed(create("", "main", "title", "t"), "PullRequest", "head", "invalid");
    assertValidationFailed(
        create("feature", "nothing", "title", "t"), "PullRequest", "base", "invalid");
    assertValidationFailed(
        create("nothing", "main", "title", "t"), "PullRequest", "head", "invalid");
    assertCustom(create("main", "main", "title", "t"), "No commits between main and main");
    assertCustom(
        create("feature", "main", "title", "again"),
        "A pull request already exists for " + login + ":feature.");
    assertGitHubError(
        api().post(repo + "/pulls", "[]", bearer(owner)), 400, "Problems parsing JSON");
  }

  @Test
  void unrelatedHistories() {
    String tree =
        api().get(repo + "/git/commits/" + initial, owner).json().get("tree").get("sha").asString();
    String root =
        api()
            .post(repo + "/git/commits", json("message", "Root", "tree", tree), bearer(owner))
            .json()
            .get("sha")
            .asString();
    api().post(repo + "/git/refs", json("ref", "refs/heads/orphan", "sha", root), bearer(owner));

    assertCustom(
        create("orphan", "main", "title", "t"),
        "The orphan branch has no history in common with main");
  }

  /** {@code issue}: an open issue becomes the pull request, with its number, title and body. */
  @Test
  void fromAnIssue() throws Exception {
    api().post(repo + "/issues", json("title", "Widgets", "body", "Please"), bearer(owner));
    api().post(repo + "/issues", json("title", "Closed"), bearer(owner));
    api().patch(repo + "/issues/2", json("state", "closed"), bearer(owner));
    branch("feature", "f.txt", "f\n", "F");

    Api.Response created = create("feature", "main", "issue", 1);

    assertThat(created.status()).isEqualTo(201);
    assertThat(created.json().get("number").asInt()).isEqualTo(1);
    assertThat(created.json().get("title").asString()).isEqualTo("Widgets");
    assertThat(created.json().get("body").asString()).isEqualTo("Please");
    api().patch(repo + "/pulls/1", json("state", "closed"), bearer(owner));
    assertValidationFailed(
        create("feature", "main", "issue", 1), "PullRequest", "issue", "invalid");
    assertValidationFailed(
        create("feature", "main", "issue", 2), "PullRequest", "issue", "invalid");
    assertValidationFailed(
        create("feature", "main", "issue", 9), "PullRequest", "issue", "invalid");
  }

  @Test
  void updates() throws Exception {
    branch("feature", "f.txt", "f\n", "F");
    local.checkout("main");
    branch("develop", "d.txt", "d\n", "D");
    open("feature");

    JsonNode updated =
        api()
            .patch(
                repo + "/pulls/1",
                json(
                    "title",
                    "Better",
                    "body",
                    "Now",
                    "maintainer_can_modify",
                    true,
                    "base",
                    "develop"),
                bearer(owner))
            .json();

    assertThat(updated.get("title").asString()).isEqualTo("Better");
    assertThat(updated.get("body").asString()).isEqualTo("Now");
    assertThat(updated.get("maintainer_can_modify").asBoolean()).isTrue();
    assertThat(updated.get("base").get("ref").asString()).isEqualTo("develop");
    JsonNode cleared = api().patch(repo + "/pulls/1", json("body", null), bearer(owner)).json();
    assertThat(cleared.get("body").isNull()).isTrue();
    assertThat(cleared.get("title").asString()).isEqualTo("Better");
    assertValidationFailed(
        api().patch(repo + "/pulls/1", json("base", "feature"), bearer(owner)),
        "PullRequest",
        "base",
        "invalid");
    assertValidationFailed(
        api().patch(repo + "/pulls/1", json("base", "nothing"), bearer(owner)),
        "PullRequest",
        "base",
        "invalid");
    assertValidationFailed(
        api().patch(repo + "/pulls/1", json("state", "merged"), bearer(owner)),
        "PullRequest",
        "state",
        "invalid");
    assertValidationFailed(
        api().patch(repo + "/pulls/1", json("maintainer_can_modify", 1), bearer(owner)),
        "PullRequest",
        "maintainer_can_modify",
        "invalid");
    assertGitHubError(
        api().patch(repo + "/pulls/1", "1", bearer(owner)), 400, "Problems parsing JSON");
  }

  /** Two open pull requests for the same branches can't be: not by reopening, nor by rebasing. */
  @Test
  void onlyOneOpenPerBranches() throws Exception {
    branch("feature", "f.txt", "f\n", "F");
    local.checkout("main");
    branch("develop", "d.txt", "d\n", "D");
    open("feature");
    api().patch(repo + "/pulls/1", json("state", "closed"), bearer(owner));
    open("feature");
    assertThat(create("feature", "develop", "title", "into develop").status()).isEqualTo(201);
    String exists = "A pull request already exists for " + login + ":feature.";

    assertCustom(api().patch(repo + "/pulls/1", json("state", "open"), bearer(owner)), exists);
    assertCustom(api().patch(repo + "/pulls/3", json("base", "main"), bearer(owner)), exists);
  }

  @Test
  void closeAndReopen() throws Exception {
    String head = branch("feature", "f.txt", "f\n", "F");
    open("feature");

    JsonNode closed = api().patch(repo + "/pulls/1", json("state", "closed"), bearer(owner)).json();
    assertThat(closed.get("state").asString()).isEqualTo("closed");
    assertThat(closed.get("closed_at").isNull()).isFalse();
    assertThat(closed.get("mergeable").isNull()).isTrue();
    assertThat(closed.get("mergeable_state").asString()).isEqualTo("unknown");
    assertCustom(
        api().patch(repo + "/pulls/1", json("base", "feature"), bearer(owner)),
        "Cannot change the base branch of a closed pull request.");

    // A closed pull request keeps the head it had, wherever the branch goes.
    local.commit("g.txt", "g\n", "G");
    push("feature");
    assertThat(get(1).get("head").get("sha").asString()).isEqualTo(head);

    JsonNode reopened = api().patch(repo + "/pulls/1", json("state", "open"), bearer(owner)).json();
    assertThat(reopened.get("state").asString()).isEqualTo("open");
    assertThat(reopened.get("closed_at").isNull()).isTrue();
    assertThat(reopened.get("commits").asInt()).isEqualTo(2);
  }

  /** An open pull request whose head branch is deleted can't be checked, nor reopened. */
  @Test
  void deletedBranches() throws Exception {
    String head = branch("feature", "f.txt", "f\n", "F");
    open("feature");
    api().delete(repo + "/git/refs/heads/feature", bearer(owner));

    JsonNode pr = get(1);
    assertThat(pr.get("head").get("sha").asString()).isEqualTo(head);
    assertThat(pr.get("mergeable").isNull()).isTrue();
    assertThat(pr.get("mergeable_state").asString()).isEqualTo("unknown");
    api().patch(repo + "/pulls/1", json("state", "closed"), bearer(owner));
    assertCustom(
        api().patch(repo + "/pulls/1", json("state", "open"), bearer(owner)),
        "Cannot reopen: the feature branch is gone.");
  }

  @Test
  void drafts() throws Exception {
    branch("feature", "f.txt", "f\n", "F");

    JsonNode draft = create("feature", "main", "title", "WIP", "draft", true).json();

    assertThat(draft.get("draft").asBoolean()).isTrue();
    assertThat(draft.get("mergeable_state").asString()).isEqualTo("draft");
    assertThat(api().get(repo + "/issues/1", owner).json().get("draft").asBoolean()).isTrue();
  }

  @Test
  void unknownPullRequests() {
    assertGitHubError(api().get(repo + "/pulls/1", owner), 404, "Not Found");
    assertGitHubError(api().get(repo + "/pulls/one", owner), 404, "Not Found");
    assertGitHubError(
        api().patch(repo + "/pulls/1", json("title", "t"), bearer(owner)), 404, "Not Found");
  }

  /**
   * Reading takes read access. Opening one takes push access: hubstitute has no forks to open one
   * from. Its author and those with push access may change it.
   */
  @Test
  void access() throws Exception {
    branch("feature", "f.txt", "f\n", "F");
    open("feature");
    Token stranger = bootstrap.loggedInUser("stranger");

    assertThat(api().get(repo + "/pulls/1").status()).isEqualTo(200);
    assertThat(api().get(repo + "/pulls", stranger).status()).isEqualTo(200);
    assertGitHubError(
        api()
            .post(
                repo + "/pulls",
                json("head", "feature", "base", "main", "title", "t"),
                bearer(stranger)),
        403,
        "Must have push access to Repository.");
    assertGitHubError(
        api().post(repo + "/pulls", json("head", "feature", "base", "main", "title", "t")),
        401,
        "Requires authentication");
    assertGitHubError(
        api().patch(repo + "/pulls/1", json("title", "t"), bearer(stranger)),
        403,
        "Must have push access to Repository.");
    assertGitHubError(
        api().patch(repo + "/pulls/1", json("title", "t")), 401, "Requires authentication");

    api().patch(repo, json("private", true), bearer(owner));
    assertGitHubError(api().get(repo + "/pulls/1", stranger), 404, "Not Found");

    api().patch(repo, json("archived", true), bearer(owner));
    assertGitHubError(
        api().patch(repo + "/pulls/1", json("title", "t"), bearer(owner)),
        403,
        "Repository was archived so is read-only.");
  }

  /** The author may change their pull request without push access, e.g. after leaving the org. */
  @Test
  void authorsChangeTheirOwn() throws Exception {
    Token member = bootstrap.loggedInUser("member");
    String memberLogin = bootstrap.login(member);
    String org = bootstrap.organization("octo-org", login);
    bootstrap.addMember(org, memberLogin, "member");
    api().post("/orgs/" + org + "/repos", json("name", "example-repo"), bearer(owner));
    String orgRepo = "/repos/" + org + "/example-repo";
    url = baseUrl() + "/" + org + "/example-repo.git";
    push("main");
    branch("feature", "f.txt", "f\n", "F");
    assertThat(
            api()
                .post(
                    orgRepo + "/pulls",
                    json("head", "feature", "base", "main", "title", "Mine"),
                    bearer(member))
                .status())
        .isEqualTo(201);
    api().delete("/orgs/" + org + "/memberships/" + memberLogin, bearer(owner));

    Api.Response changed =
        api().patch(orgRepo + "/pulls/1", json("title", "Still mine"), bearer(member));

    assertThat(changed.status()).as(changed.body()).isEqualTo(200);
    assertThat(changed.json().get("author_association").asString()).isEqualTo("NONE");
    assertGitHubError(
        api().put(orgRepo + "/pulls/1/merge", "{}", bearer(member)),
        403,
        "Must have push access to Repository.");
  }
}
