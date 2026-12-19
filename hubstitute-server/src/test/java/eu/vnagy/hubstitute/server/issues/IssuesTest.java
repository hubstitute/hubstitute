package eu.vnagy.hubstitute.server.issues;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Issues: create, get and update (DESIGN.md §5, "Issues (v1)"). Listing is in {@link
 * IssueListTest}, comments in {@link IssueCommentsTest}.
 */
class IssuesTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token owner;
  private String ownerLogin;
  private String repo;

  @BeforeEach
  void setUp() {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    ownerLogin = bootstrap.login(owner);
    repo = "/repos/" + ownerLogin + "/example-repo";
    assertThat(api().post("/user/repos", json("name", "example-repo"), bearer(owner)).status())
        .isEqualTo(201);
  }

  @Test
  void theIssueRepresentation() {
    Api.Response created =
        api()
            .post(
                repo + "/issues",
                json("title", "Found a bug", "body", "It's broken"),
                bearer(owner));

    assertThat(created.status()).isEqualTo(201);
    JsonNode issue = created.json();
    String self = baseUrl() + repo + "/issues/1";
    assertThat(created.header("Location")).isEqualTo(self);
    assertThat(issue.get("number").asInt()).isEqualTo(1);
    assertThat(issue.get("title").asString()).isEqualTo("Found a bug");
    assertThat(issue.get("body").asString()).isEqualTo("It's broken");
    assertThat(issue.get("state").asString()).isEqualTo("open");
    assertThat(issue.get("state_reason").isNull()).isTrue();
    assertThat(issue.get("user").get("login").asString()).isEqualTo(ownerLogin);
    assertThat(issue.get("author_association").asString()).isEqualTo("OWNER");
    assertThat(issue.get("url").asString()).isEqualTo(self);
    assertThat(issue.get("repository_url").asString()).isEqualTo(baseUrl() + repo);
    assertThat(issue.get("comments_url").asString()).isEqualTo(self + "/comments");
    assertThat(issue.get("labels_url").asString()).isEqualTo(self + "/labels{/name}");
    assertThat(issue.get("html_url").asString())
        .isEqualTo(baseUrl() + "/" + ownerLogin + "/example-repo/issues/1");
    assertThat(issue.get("labels")).isEmpty();
    assertThat(issue.get("assignees")).isEmpty();
    assertThat(issue.get("milestone").isNull()).isTrue();
    assertThat(issue.get("locked").asBoolean()).isFalse();
    assertThat(issue.get("comments").asInt()).isZero();
    assertThat(issue.get("closed_at").isNull()).isTrue();
    assertThat(issue.get("closed_by").isNull()).isTrue();
    assertThat(issue.get("reactions").get("total_count").asInt()).isZero();
    assertThat(issue.has("pull_request")).isFalse();

    JsonNode fetched = api().get(repo + "/issues/1", owner).json();
    assertThat(fetched.get("id").asLong()).isEqualTo(issue.get("id").asLong());
    assertThat(fetched.get("created_at").asString()).isEqualTo(issue.get("created_at").asString());
  }

  /** Each repository counts on its own, from 1. */
  @Test
  void numbersArePerRepository() {
    api().post("/user/repos", json("name", "other-repo"), bearer(owner));
    String other = "/repos/" + ownerLogin + "/other-repo";

    assertThat(number(repo, "one")).isEqualTo(1);
    assertThat(number(repo, "two")).isEqualTo(2);
    assertThat(number(other, "one")).isEqualTo(1);
    assertThat(number(repo, "three")).isEqualTo(3);
  }

  /** Issues created at the same time get distinct numbers. */
  @Test
  void concurrentIssuesGetDistinctNumbers() throws Exception {
    try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Callable<Integer>> creates =
          java.util.stream.IntStream.range(0, 10)
              .<Callable<Integer>>mapToObj(i -> () -> number(repo, "issue " + i))
              .toList();
      List<Integer> numbers = executor.invokeAll(creates).stream().map(IssuesTest::result).toList();
      assertThat(numbers).containsExactlyInAnyOrder(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
    }
  }

  private static Integer result(Future<Integer> future) {
    try {
      return future.get();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** The description allows a number as the title. */
  @Test
  void aNumberAsTitle() {
    Api.Response created = api().post(repo + "/issues", "{\"title\": 42}", bearer(owner));

    assertThat(created.status()).isEqualTo(201);
    assertThat(created.json().get("title").asString()).isEqualTo("42");
    assertThat(created.json().get("body").isNull()).isTrue();
  }

  @Test
  void invalidCreateRequests() {
    assertValidationFailed(
        api().post(repo + "/issues", json("body", "no title"), bearer(owner)),
        "Issue",
        "title",
        "missing_field");
    assertValidationFailed(
        api().post(repo + "/issues", json("title", "  "), bearer(owner)),
        "Issue",
        "title",
        "missing_field");
    assertValidationFailed(
        api().post(repo + "/issues", "{\"title\": null}", bearer(owner)),
        "Issue",
        "title",
        "missing_field");
    assertValidationFailed(
        api().post(repo + "/issues", json("title", "x".repeat(257)), bearer(owner)),
        "Issue",
        "title",
        "invalid");
    assertValidationFailed(
        api().post(repo + "/issues", json("title", true), bearer(owner)),
        "Issue",
        "title",
        "invalid");
    assertValidationFailed(
        api().post(repo + "/issues", json("title", "t", "body", 3), bearer(owner)),
        "Issue",
        "body",
        "invalid");
    assertValidationFailed(
        api().post(repo + "/issues", json("title", "t", "body", "x".repeat(65537)), bearer(owner)),
        "Issue",
        "body",
        "invalid");
    assertValidationFailed(
        api().post(repo + "/issues", json("title", "t", "assignees", "alice"), bearer(owner)),
        "Issue",
        "assignees",
        "invalid");
    assertValidationFailed(
        api().post(repo + "/issues", json("title", "t", "assignees", List.of(1)), bearer(owner)),
        "Issue",
        "assignees",
        "invalid");
    assertValidationFailed(
        api().post(repo + "/issues", json("title", "t", "labels", "bug"), bearer(owner)),
        "Issue",
        "labels",
        "invalid");
    assertGitHubError(
        api().post(repo + "/issues", "[]", bearer(owner)), 400, "Problems parsing JSON");
    assertGitHubError(
        api().post(repo + "/issues", "not json", bearer(owner)), 400, "Problems parsing JSON");
    // Nothing was created by any of these.
    assertThat(number(repo, "valid")).isEqualTo(1);
  }

  /**
   * hubstitute has no milestones, labels, issue types or sub-issues yet: asking for one is refused.
   * An empty label list (which {@code hub4j/github-api} always sends) asks for nothing. Issue
   * statuses and fields are ignored, as GitHub documents for repositories without them.
   */
  @Test
  void unmodelledProperties() {
    assertValidationFailed(
        api().post(repo + "/issues", json("title", "t", "milestone", 1), bearer(owner)),
        "Issue",
        "milestone",
        "invalid");
    assertValidationFailed(
        api().post(repo + "/issues", json("title", "t", "labels", List.of("bug")), bearer(owner)),
        "Issue",
        "labels",
        "custom");
    assertValidationFailed(
        api().post(repo + "/issues", json("title", "t", "type", "Bug"), bearer(owner)),
        "Issue",
        "type",
        "invalid");
    assertValidationFailed(
        api().post(repo + "/issues", json("title", "t", "parent_issue_id", 7), bearer(owner)),
        "Issue",
        "parent_issue_id",
        "custom");

    Api.Response created =
        api()
            .post(
                repo + "/issues",
                "{\"title\": \"t\", \"labels\": [], \"milestone\": null, \"type\": null,"
                    + " \"status\": \"Todo\", \"issue_field_values\": []}",
                bearer(owner));
    assertThat(created.status()).isEqualTo(201);
    assertThat(created.json().get("number").asInt()).isEqualTo(1);
  }

  /** Assignees need push access to the repository; each counts once. */
  @Test
  void assignees() {
    String org = bootstrap.organization("octo-org", ownerLogin);
    Token member = bootstrap.loggedInUser("member");
    String memberLogin = bootstrap.login(member);
    bootstrap.addMember(org, memberLogin, "member");
    api().post("/orgs/" + org + "/repos", json("name", "org-repo"), bearer(owner));
    String orgRepo = "/repos/" + org + "/org-repo";

    Api.Response created =
        api()
            .post(
                orgRepo + "/issues",
                json("title", "t", "assignees", List.of(memberLogin, ownerLogin, memberLogin)),
                bearer(owner));

    assertThat(created.status()).isEqualTo(201);
    assertThat(created.json().get("assignees"))
        .extracting(a -> a.get("login").asString())
        .containsExactlyInAnyOrder(memberLogin, ownerLogin);
    // Org owners are members, too.
    assertThat(created.json().get("author_association").asString()).isEqualTo("MEMBER");

    String stranger = bootstrap.login(bootstrap.loggedInUser("stranger"));
    assertValidationFailed(
        api()
            .post(
                orgRepo + "/issues",
                json("title", "t", "assignees", List.of(stranger)),
                bearer(owner)),
        "Issue",
        "assignees",
        "invalid");
    assertValidationFailed(
        api()
            .post(
                orgRepo + "/issues",
                json("title", "t", "assignees", List.of("no-such-user")),
                bearer(owner)),
        "Issue",
        "assignees",
        "invalid");
    assertValidationFailed(
        api()
            .post(
                orgRepo + "/issues", json("title", "t", "assignees", List.of(org)), bearer(owner)),
        "Issue",
        "assignees",
        "invalid");
  }

  /**
   * Anyone authenticated who can read a repository may open issues. Without push access, assignees,
   * milestones and labels are silently dropped, as GitHub documents.
   */
  @Test
  void strangersOpenIssuesInPublicRepositories() {
    Token stranger = bootstrap.loggedInUser("stranger");

    Api.Response created =
        api()
            .post(
                repo + "/issues",
                json(
                    "title",
                    "t",
                    "assignees",
                    List.of(ownerLogin),
                    "labels",
                    List.of("bug"),
                    "milestone",
                    3),
                bearer(stranger));

    assertThat(created.status()).isEqualTo(201);
    assertThat(created.json().get("assignees")).isEmpty();
    assertThat(created.json().get("author_association").asString()).isEqualTo("NONE");
    assertThat(api().get(repo + "/issues/1").status()).isEqualTo(200);
  }

  @Test
  void access() {
    api().post("/user/repos", json("name", "private-repo", "private", true), bearer(owner));
    String privateRepo = "/repos/" + ownerLogin + "/private-repo";
    api().post(privateRepo + "/issues", json("title", "secret"), bearer(owner));
    Token stranger = bootstrap.loggedInUser("stranger");

    assertGitHubError(
        api().post(repo + "/issues", json("title", "t")), 401, "Requires authentication");
    assertGitHubError(
        api().post(privateRepo + "/issues", json("title", "t"), bearer(stranger)),
        404,
        "Not Found");
    assertGitHubError(api().get(privateRepo + "/issues/1", stranger), 404, "Not Found");
    assertGitHubError(api().get(privateRepo + "/issues/1"), 404, "Not Found");
    assertGitHubError(api().get(repo + "/issues/1", owner), 404, "Not Found");
    assertGitHubError(api().get(repo + "/issues/one", owner), 404, "Not Found");
    assertGitHubError(api().get(repo + "/issues/99999999999", owner), 404, "Not Found");
    assertGitHubError(
        api().get("/repos/" + ownerLogin + "/no-such-repo/issues/1", owner), 404, "Not Found");
  }

  /** A repository with issues turned off answers {@code 410 Gone} for them. */
  @Test
  void disabledIssues() {
    api().post(repo + "/issues", json("title", "t"), bearer(owner));
    api().patch(repo, json("has_issues", false), bearer(owner));

    assertGitHubError(
        api().get(repo + "/issues/1", owner), 410, "Issues are disabled for this repo");
    assertGitHubError(api().get(repo + "/issues", owner), 410, "Issues are disabled for this repo");
    assertGitHubError(
        api().post(repo + "/issues", json("title", "t"), bearer(owner)),
        410,
        "Issues are disabled for this repo");
  }

  /** Archived repositories are read-only. */
  @Test
  void archivedRepositories() {
    api().post(repo + "/issues", json("title", "t"), bearer(owner));
    api().patch(repo, json("archived", true), bearer(owner));

    assertGitHubError(
        api().post(repo + "/issues", json("title", "t"), bearer(owner)),
        403,
        "Repository was archived so is read-only.");
    assertGitHubError(
        api().patch(repo + "/issues/1", json("title", "u"), bearer(owner)),
        403,
        "Repository was archived so is read-only.");
    assertThat(api().get(repo + "/issues/1", owner).status()).isEqualTo(200);
  }

  @Test
  void updatingTitleAndBody() {
    api().post(repo + "/issues", json("title", "t", "body", "b"), bearer(owner));

    JsonNode updated =
        api().patch(repo + "/issues/1", json("title", "new title"), bearer(owner)).json();
    assertThat(updated.get("title").asString()).isEqualTo("new title");
    assertThat(updated.get("body").asString()).isEqualTo("b");

    updated = api().patch(repo + "/issues/1", "{\"body\": null}", bearer(owner)).json();
    assertThat(updated.get("title").asString()).isEqualTo("new title");
    assertThat(updated.get("body").isNull()).isTrue();

    // An empty change changes nothing.
    Api.Response unchanged = api().patch(repo + "/issues/1", "{}", bearer(owner));
    assertThat(unchanged.status()).isEqualTo(200);
    assertThat(unchanged.json().get("updated_at").asString())
        .isEqualTo(updated.get("updated_at").asString());
  }

  /**
   * Closing records when, by whom and why: {@code completed} unless the request says otherwise.
   * Reopening is {@code reopened}.
   */
  @Test
  void closingAndReopening() {
    Token member = memberOfOrgRepo();
    String orgRepo = this.orgRepo;
    api().post(orgRepo + "/issues", json("title", "t"), bearer(owner));

    JsonNode closed =
        api().patch(orgRepo + "/issues/1", json("state", "closed"), bearer(member)).json();
    assertThat(closed.get("state").asString()).isEqualTo("closed");
    assertThat(closed.get("state_reason").asString()).isEqualTo("completed");
    assertThat(closed.get("closed_at").isNull()).isFalse();
    assertThat(closed.get("closed_by").get("login").asString()).isEqualTo(bootstrap.login(member));

    // The reason counts only when the state changes.
    JsonNode stillClosed =
        api()
            .patch(
                orgRepo + "/issues/1",
                json("state", "closed", "state_reason", "not_planned"),
                bearer(owner))
            .json();
    assertThat(stillClosed.get("state_reason").asString()).isEqualTo("completed");
    assertThat(stillClosed.get("closed_by").get("login").asString())
        .isEqualTo(bootstrap.login(member));

    JsonNode reopened =
        api().patch(orgRepo + "/issues/1", json("state", "open"), bearer(owner)).json();
    assertThat(reopened.get("state").asString()).isEqualTo("open");
    assertThat(reopened.get("state_reason").asString()).isEqualTo("reopened");
    assertThat(reopened.get("closed_at").isNull()).isTrue();
    assertThat(reopened.get("closed_by").isNull()).isTrue();

    JsonNode notPlanned =
        api()
            .patch(
                orgRepo + "/issues/1",
                json("state", "closed", "state_reason", "not_planned"),
                bearer(owner))
            .json();
    assertThat(notPlanned.get("state_reason").asString()).isEqualTo("not_planned");
    assertThat(notPlanned.get("closed_by").get("login").asString()).isEqualTo(ownerLogin);

    JsonNode reopenedExplicitly =
        api()
            .patch(
                orgRepo + "/issues/1",
                json("state", "open", "state_reason", "reopened"),
                bearer(owner))
            .json();
    assertThat(reopenedExplicitly.get("state_reason").asString()).isEqualTo("reopened");
  }

  @Test
  void invalidUpdates() {
    api().post(repo + "/issues", json("title", "t"), bearer(owner));

    assertValidationFailed(
        api().patch(repo + "/issues/1", json("state", "done"), bearer(owner)),
        "Issue",
        "state",
        "invalid");
    assertValidationFailed(
        api().patch(repo + "/issues/1", json("state", 1), bearer(owner)),
        "Issue",
        "state",
        "invalid");
    assertValidationFailed(
        api()
            .patch(
                repo + "/issues/1",
                json("state", "closed", "state_reason", "fixed"),
                bearer(owner)),
        "Issue",
        "state_reason",
        "invalid");
    assertValidationFailed(
        api().patch(repo + "/issues/1", json("state", "closed", "state_reason", 1), bearer(owner)),
        "Issue",
        "state_reason",
        "invalid");
    assertValidationFailed(
        api()
            .patch(
                repo + "/issues/1",
                json("state", "closed", "state_reason", "reopened"),
                bearer(owner)),
        "Issue",
        "state_reason",
        "invalid");
    assertValidationFailed(
        api().patch(repo + "/issues/1", "{\"title\": null}", bearer(owner)),
        "Issue",
        "title",
        "missing_field");
    assertValidationFailed(
        api().patch(repo + "/issues/1", json("milestone", 2), bearer(owner)),
        "Issue",
        "milestone",
        "invalid");
    assertGitHubError(
        api().patch(repo + "/issues/1", "[]", bearer(owner)), 400, "Problems parsing JSON");

    api().patch(repo + "/issues/1", json("state", "closed"), bearer(owner));
    assertValidationFailed(
        api()
            .patch(
                repo + "/issues/1",
                json("state", "open", "state_reason", "completed"),
                bearer(owner)),
        "Issue",
        "state_reason",
        "invalid");
    assertThat(api().get(repo + "/issues/1", owner).json().get("state").asString())
        .isEqualTo("closed");
  }

  /**
   * The author may change their own issue without push access, but not its assignees (silently
   * dropped). Others without push access get {@code 403}; anonymous callers {@code 401}.
   */
  @Test
  void whoMayUpdate() {
    Token author = bootstrap.loggedInUser("author");
    api().post(repo + "/issues", json("title", "t"), bearer(author));
    Token stranger = bootstrap.loggedInUser("stranger");

    JsonNode updated =
        api()
            .patch(
                repo + "/issues/1",
                json("title", "mine", "state", "closed", "assignees", List.of(ownerLogin)),
                bearer(author))
            .json();
    assertThat(updated.get("title").asString()).isEqualTo("mine");
    assertThat(updated.get("state").asString()).isEqualTo("closed");
    assertThat(updated.get("assignees")).isEmpty();

    assertGitHubError(
        api().patch(repo + "/issues/1", json("title", "theirs"), bearer(stranger)),
        403,
        "Must have push access to Repository.");
    assertGitHubError(
        api().patch(repo + "/issues/1", json("title", "anyone's")), 401, "Requires authentication");
    assertGitHubError(
        api().patch(repo + "/issues/2", json("title", "none"), bearer(owner)), 404, "Not Found");

    JsonNode byOwner =
        api().patch(repo + "/issues/1", json("title", "owner's"), bearer(owner)).json();
    assertThat(byOwner.get("title").asString()).isEqualTo("owner's");
  }

  /** Assignees are replaced by the request's; an empty list clears them. */
  @Test
  void changingAssignees() {
    Token member = memberOfOrgRepo();
    String memberLogin = bootstrap.login(member);
    api().post(orgRepo + "/issues", json("title", "t"), bearer(owner));

    JsonNode assigned =
        api()
            .patch(orgRepo + "/issues/1", json("assignees", List.of(memberLogin)), bearer(owner))
            .json();
    assertThat(assigned.get("assignees"))
        .extracting(a -> a.get("login").asString())
        .containsExactly(memberLogin);

    // The same assignees again change nothing.
    JsonNode same =
        api()
            .patch(orgRepo + "/issues/1", json("assignees", List.of(memberLogin)), bearer(member))
            .json();
    assertThat(same.get("updated_at").asString()).isEqualTo(assigned.get("updated_at").asString());

    JsonNode both =
        api()
            .patch(
                orgRepo + "/issues/1",
                json("assignees", List.of(ownerLogin, memberLogin)),
                bearer(owner))
            .json();
    assertThat(both.get("assignees"))
        .extracting(a -> a.get("login").asString())
        .containsExactlyInAnyOrder(ownerLogin, memberLogin);
    assertThat(api().get(orgRepo + "/issues/1", owner).json().get("assignees")).hasSize(2);

    JsonNode cleared =
        api().patch(orgRepo + "/issues/1", json("assignees", List.of()), bearer(owner)).json();
    assertThat(cleared.get("assignees")).isEmpty();
  }

  /** {@code open_issues_count} counts open issues. */
  @Test
  void openIssueCount() {
    api().post(repo + "/issues", json("title", "one"), bearer(owner));
    api().post(repo + "/issues", json("title", "two"), bearer(owner));
    api().patch(repo + "/issues/1", json("state", "closed"), bearer(owner));

    JsonNode repository = api().get(repo, owner).json();
    assertThat(repository.get("open_issues_count").asInt()).isEqualTo(1);
    assertThat(repository.get("open_issues").asInt()).isEqualTo(1);
  }

  /** Issues and their comments go away with their repository. */
  @Test
  void deletingTheRepository() {
    api()
        .post(
            repo + "/issues", json("title", "t", "assignees", List.of(ownerLogin)), bearer(owner));
    api().post(repo + "/issues/1/comments", json("body", "c"), bearer(owner));

    assertThat(api().delete(repo, bearer(owner)).status()).isEqualTo(204);
    api().post("/user/repos", json("name", "example-repo"), bearer(owner));
    assertGitHubError(api().get(repo + "/issues/1", owner), 404, "Not Found");
    assertThat(number(repo, "again")).isEqualTo(1);
  }

  private String orgRepo;

  /** An organisation repository and a member of the organisation (push access). */
  private Token memberOfOrgRepo() {
    String org = bootstrap.organization("octo-org", ownerLogin);
    Token member = bootstrap.loggedInUser("member");
    bootstrap.addMember(org, bootstrap.login(member), "member");
    api().post("/orgs/" + org + "/repos", json("name", "org-repo"), bearer(owner));
    orgRepo = "/repos/" + org + "/org-repo";
    return member;
  }

  private int number(String repository, String title) {
    Api.Response created = api().post(repository + "/issues", json("title", title), bearer(owner));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    return created.json().get("number").asInt();
  }
}
