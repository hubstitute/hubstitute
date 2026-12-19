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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Issue comments: per issue and repository-wide; create, get, update and delete. */
class IssueCommentsTest extends IntegrationTest {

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
    api().post("/user/repos", json("name", "example-repo"), bearer(owner));
    api().post(repo + "/issues", json("title", "first issue"), bearer(owner));
    api().post(repo + "/issues", json("title", "second issue"), bearer(owner));
  }

  @Test
  void theCommentRepresentation() {
    JsonNode before = api().get(repo + "/issues/1", owner).json();
    Api.Response created = comment(owner, 1, "Me too");

    assertThat(created.status()).isEqualTo(201);
    JsonNode comment = created.json();
    long id = comment.get("id").asLong();
    String self = baseUrl() + repo + "/issues/comments/" + id;
    assertThat(created.header("Location")).isEqualTo(self);
    assertThat(comment.get("url").asString()).isEqualTo(self);
    assertThat(comment.get("body").asString()).isEqualTo("Me too");
    assertThat(comment.get("user").get("login").asString()).isEqualTo(ownerLogin);
    assertThat(comment.get("author_association").asString()).isEqualTo("OWNER");
    assertThat(comment.get("issue_url").asString()).isEqualTo(baseUrl() + repo + "/issues/1");
    assertThat(comment.get("html_url").asString())
        .isEqualTo(baseUrl() + "/" + ownerLogin + "/example-repo/issues/1#issuecomment-" + id);
    assertThat(comment.get("reactions").get("url").asString()).isEqualTo(self + "/reactions");

    assertThat(api().get(repo + "/issues/comments/" + id, owner).json().get("body").asString())
        .isEqualTo("Me too");
    // The issue counts it, and counts as updated.
    JsonNode after = api().get(repo + "/issues/1", owner).json();
    assertThat(after.get("comments").asInt()).isEqualTo(1);
    assertThat(after.get("updated_at").asString())
        .isGreaterThanOrEqualTo(before.get("updated_at").asString());
  }

  /** An issue's comments, oldest first, paginated. */
  @Test
  void listingAnIssuesComments() {
    for (String body : List.of("a", "b", "c")) {
      comment(owner, 1, body);
    }
    comment(owner, 2, "elsewhere");

    assertThat(bodies(api().get(repo + "/issues/1/comments", owner)))
        .containsExactly("a", "b", "c");
    Api.Response page = api().get(repo + "/issues/1/comments?per_page=2&page=2", owner);
    assertThat(bodies(page)).containsExactly("c");
    assertThat(page.header("Link")).contains("rel=\"prev\"");
    assertThat(bodies(api().get(repo + "/issues/1/comments?since=2999-01-01T00:00:00Z", owner)))
        .isEmpty();
    assertThat(bodies(api().get(repo + "/issues/1/comments?since=2000-01-01T00:00:00Z", owner)))
        .hasSize(3);
    assertThat(bodies(api().get(repo + "/issues/2/comments"))).containsExactly("elsewhere");
    assertGitHubError(api().get(repo + "/issues/3/comments", owner), 404, "Not Found");
    assertValidationFailed(
        api().get(repo + "/issues/1/comments?since=soon", owner), "Issue", "since", "invalid");
  }

  /**
   * All of the repository's comments: oldest first; {@code direction} counts only with {@code
   * sort}, as GitHub documents.
   */
  @Test
  void listingTheRepositorysComments() {
    long a = comment(owner, 1, "a").json().get("id").asLong();
    comment(owner, 2, "b");
    comment(owner, 1, "c");
    api().patch(repo + "/issues/comments/" + a, json("body", "a2"), bearer(owner));

    String comments = repo + "/issues/comments";
    assertThat(bodies(api().get(comments, owner))).containsExactly("a2", "b", "c");
    assertThat(bodies(api().get(comments + "?direction=desc", owner)))
        .containsExactly("a2", "b", "c");
    assertThat(bodies(api().get(comments + "?sort=created&direction=desc", owner)))
        .containsExactly("c", "b", "a2");
    assertThat(bodies(api().get(comments + "?sort=updated", owner)))
        .containsExactly("b", "c", "a2");
    assertThat(bodies(api().get(comments + "?sort=updated&direction=desc", owner)))
        .containsExactly("a2", "c", "b");
    assertThat(bodies(api().get(comments + "?since=2999-01-01T00:00:00Z", owner))).isEmpty();
    assertThat(bodies(api().get(comments + "?per_page=1&page=3", owner))).containsExactly("c");
    assertValidationFailed(api().get(comments + "?sort=size", owner), "Issue", "sort", "invalid");
    assertValidationFailed(
        api().get(comments + "?sort=created&direction=up", owner), "Issue", "direction", "invalid");
  }

  @Test
  void invalidComments() {
    assertValidationFailed(
        api().post(repo + "/issues/1/comments", "{}", bearer(owner)),
        "IssueComment",
        "body",
        "missing_field");
    assertValidationFailed(
        api().post(repo + "/issues/1/comments", "{\"body\": null}", bearer(owner)),
        "IssueComment",
        "body",
        "missing_field");
    assertValidationFailed(
        api().post(repo + "/issues/1/comments", json("body", " "), bearer(owner)),
        "IssueComment",
        "body",
        "missing_field");
    assertValidationFailed(
        api().post(repo + "/issues/1/comments", json("body", 5), bearer(owner)),
        "IssueComment",
        "body",
        "invalid");
    assertValidationFailed(
        api().post(repo + "/issues/1/comments", json("body", "x".repeat(65537)), bearer(owner)),
        "IssueComment",
        "body",
        "invalid");
    assertGitHubError(
        api().post(repo + "/issues/1/comments", "\"text\"", bearer(owner)),
        400,
        "Problems parsing JSON");
    assertGitHubError(
        api().post(repo + "/issues/9/comments", json("body", "x"), bearer(owner)),
        404,
        "Not Found");
    assertThat(api().get(repo + "/issues/1", owner).json().get("comments").asInt()).isZero();
  }

  /**
   * Anyone authenticated who may read the repository comments. The author changes and deletes their
   * own comment, so does everyone with push access; others get {@code 403}.
   */
  @Test
  void whoMayChangeComments() {
    Token author = bootstrap.loggedInUser("author");
    Token stranger = bootstrap.loggedInUser("stranger");
    long id = comment(author, 1, "mine").json().get("id").asLong();
    String comment = repo + "/issues/comments/" + id;

    assertThat(api().get(comment).json().get("author_association").asString()).isEqualTo("NONE");
    JsonNode edited = api().patch(comment, json("body", "edited"), bearer(author)).json();
    assertThat(edited.get("body").asString()).isEqualTo("edited");
    assertGitHubError(
        api().patch(comment, json("body", "theirs"), bearer(stranger)),
        403,
        "Must have push access to Repository.");
    assertGitHubError(
        api().delete(comment, bearer(stranger)), 403, "Must have push access to Repository.");
    assertGitHubError(api().patch(comment, json("body", "x")), 401, "Requires authentication");
    assertGitHubError(
        api().post(repo + "/issues/1/comments", json("body", "x")), 401, "Requires authentication");
    assertValidationFailed(
        api().patch(comment, json("body", ""), bearer(owner)),
        "IssueComment",
        "body",
        "missing_field");

    JsonNode moderated = api().patch(comment, json("body", "moderated"), bearer(owner)).json();
    assertThat(moderated.get("body").asString()).isEqualTo("moderated");
    assertThat(moderated.get("user").get("login").asString()).isEqualTo(bootstrap.login(author));
  }

  @Test
  void deletingComments() {
    Token author = bootstrap.loggedInUser("author");
    long mine = comment(author, 1, "mine").json().get("id").asLong();
    long other = comment(author, 1, "other").json().get("id").asLong();

    assertThat(api().delete(repo + "/issues/comments/" + mine, bearer(author)).status())
        .isEqualTo(204);
    assertThat(api().delete(repo + "/issues/comments/" + other, bearer(owner)).status())
        .isEqualTo(204);

    assertGitHubError(api().get(repo + "/issues/comments/" + mine, owner), 404, "Not Found");
    assertGitHubError(
        api().delete(repo + "/issues/comments/" + mine, bearer(owner)), 404, "Not Found");
    assertThat(api().get(repo + "/issues/1/comments", owner).json()).isEmpty();
    assertThat(api().get(repo + "/issues/1", owner).json().get("comments").asInt()).isZero();
  }

  /** A comment belongs to its repository: other repositories don't find it. */
  @Test
  void unknownComments() {
    long id = comment(owner, 1, "here").json().get("id").asLong();
    api().post("/user/repos", json("name", "other-repo"), bearer(owner));
    String other = "/repos/" + ownerLogin + "/other-repo/issues/comments/";

    assertGitHubError(api().get(other + id, owner), 404, "Not Found");
    assertGitHubError(api().get(repo + "/issues/comments/abc", owner), 404, "Not Found");
    assertGitHubError(api().get(repo + "/issues/comments/" + (id + 1000), owner), 404, "Not Found");
  }

  @Test
  void disabledIssuesAndArchivedRepositories() {
    long id = comment(owner, 1, "c").json().get("id").asLong();
    api().patch(repo, json("archived", true), bearer(owner));
    assertGitHubError(comment(owner, 1, "no"), 403, "Repository was archived so is read-only.");
    assertGitHubError(
        api().delete(repo + "/issues/comments/" + id, bearer(owner)),
        403,
        "Repository was archived so is read-only.");

    api().patch(repo, json("archived", false, "has_issues", false), bearer(owner));
    assertGitHubError(
        api().get(repo + "/issues/comments/" + id, owner),
        410,
        "Issues are disabled for this repo");
    assertGitHubError(
        api().get(repo + "/issues/comments", owner), 410, "Issues are disabled for this repo");
  }

  private Api.Response comment(Token token, int issue, String body) {
    return api().post(repo + "/issues/" + issue + "/comments", json("body", body), bearer(token));
  }

  private static List<String> bodies(Api.Response response) {
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json().valueStream().map(c -> c.get("body").asString()).toList();
  }
}
