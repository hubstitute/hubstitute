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

/**
 * {@code GET /repos/{owner}/{repo}/issues}: its filters, sorting and pagination.
 *
 * <p>Four issues: #1 by the owner, assigned to the member, closed; #2 by the member, mentioning the
 * owner, with two comments; #3 by the owner, unassigned; #4 by the member, assigned to both.
 */
class IssueListTest extends IntegrationTest {

  private Token owner;
  private String ownerLogin;
  private Token member;
  private String memberLogin;
  private String repo;

  @BeforeEach
  void setUp() {
    Bootstrap bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    ownerLogin = bootstrap.login(owner);
    String org = bootstrap.organization("octo-org", ownerLogin);
    member = bootstrap.loggedInUser("member");
    memberLogin = bootstrap.login(member);
    bootstrap.addMember(org, memberLogin, "member");
    api().post("/orgs/" + org + "/repos", json("name", "example-repo"), bearer(owner));
    repo = "/repos/" + org + "/example-repo";

    create(owner, json("title", "one", "assignees", List.of(memberLogin)));
    create(member, json("title", "two", "body", "Hey @" + ownerLogin.toUpperCase() + ", look"));
    create(owner, json("title", "three", "body", "mail admin@" + ownerLogin + ".example.com"));
    create(member, json("title", "four", "assignees", List.of(ownerLogin, memberLogin)));
    api().patch(repo + "/issues/1", json("state", "closed"), bearer(owner));
    api().post(repo + "/issues/2/comments", json("body", "first"), bearer(owner));
    api().post(repo + "/issues/2/comments", json("body", "second"), bearer(owner));
  }

  /** Open issues, newest first, by default. */
  @Test
  void defaults() {
    assertThat(numbers("")).containsExactly(4, 3, 2);
  }

  @Test
  void state() {
    assertThat(numbers("?state=closed")).containsExactly(1);
    assertThat(numbers("?state=all")).containsExactly(4, 3, 2, 1);
    assertThat(numbers("?state=open")).containsExactly(4, 3, 2);
  }

  @Test
  void sorting() {
    assertThat(numbers("?state=all&direction=asc")).containsExactly(1, 2, 3, 4);
    assertThat(numbers("?state=all&sort=created&direction=desc")).containsExactly(4, 3, 2, 1);
    // #2 got comments after #1 was closed.
    assertThat(numbers("?state=all&sort=updated")).containsExactly(2, 1, 4, 3);
    assertThat(numbers("?state=all&sort=comments")).containsExactly(2, 4, 3, 1);
    assertThat(numbers("?state=all&sort=comments&direction=asc")).containsExactly(1, 3, 4, 2);
  }

  @Test
  void creator() {
    assertThat(numbers("?state=all&creator=" + memberLogin)).containsExactly(4, 2);
    assertThat(numbers("?state=all&creator=" + ownerLogin.toUpperCase())).containsExactly(3, 1);
    assertThat(numbers("?creator=no-such-user")).isEmpty();
  }

  /** {@code none} for unassigned issues, {@code *} for assigned ones, or a login. */
  @Test
  void assignee() {
    assertThat(numbers("?state=all&assignee=" + memberLogin)).containsExactly(4, 1);
    assertThat(numbers("?state=all&assignee=" + ownerLogin)).containsExactly(4);
    assertThat(numbers("?state=all&assignee=none")).containsExactly(3, 2);
    assertThat(numbers("?state=all&assignee=*")).containsExactly(4, 1);
    assertThat(numbers("?assignee=no-such-user")).isEmpty();
  }

  /**
   * {@code @login} in the body or a comment, case-insensitively; not as part of an email address.
   */
  @Test
  void mentioned() {
    assertThat(numbers("?mentioned=" + ownerLogin)).containsExactly(2);
    api().post(repo + "/issues/4/comments", json("body", "cc @" + memberLogin), bearer(owner));
    assertThat(numbers("?mentioned=" + memberLogin)).containsExactly(4);
    assertThat(numbers("?mentioned=nobody")).isEmpty();
  }

  /**
   * hubstitute has no milestones, types or issue fields: filtering on one matches nothing, and
   * {@code none} matches everything. With no labels made, a label matches nothing either ({@link
   * LabelsTest} filters by them).
   */
  @Test
  void unmodelledFilters() {
    assertThat(numbers("?labels=bug")).isEmpty();
    assertThat(numbers("?labels=")).containsExactly(4, 3, 2);
    assertThat(numbers("?milestone=*")).isEmpty();
    assertThat(numbers("?milestone=1")).isEmpty();
    assertThat(numbers("?milestone=none")).containsExactly(4, 3, 2);
    assertThat(numbers("?type=Bug")).isEmpty();
    assertThat(numbers("?type=none")).containsExactly(4, 3, 2);
    assertThat(numbers("?issue_field_values=priority:high")).isEmpty();
  }

  /** {@code since}: updated at or after it. */
  @Test
  void since() {
    assertThat(numbers("?state=all&since=2000-01-01T00:00:00Z")).containsExactly(4, 3, 2, 1);
    assertThat(numbers("?state=all&since=2999-01-01T00:00:00Z")).isEmpty();
  }

  @Test
  void invalidParameters() {
    assertValidationFailed(
        api().get(repo + "/issues?state=done", owner), "Issue", "state", "invalid");
    assertValidationFailed(
        api().get(repo + "/issues?sort=name", owner), "Issue", "sort", "invalid");
    assertValidationFailed(
        api().get(repo + "/issues?direction=up", owner), "Issue", "direction", "invalid");
    assertValidationFailed(
        api().get(repo + "/issues?since=yesterday", owner), "Issue", "since", "invalid");
  }

  @Test
  void pagination() {
    Api.Response first = api().get(repo + "/issues?state=all&per_page=3", owner);
    Api.Response second = api().get(repo + "/issues?state=all&per_page=3&page=2", owner);

    String url = baseUrl() + repo + "/issues?state=all&per_page=3&page=";
    assertThat(numbers(first)).containsExactly(4, 3, 2);
    assertThat(first.header("Link"))
        .isEqualTo("<" + url + "2>; rel=\"next\", <" + url + "2>; rel=\"last\"");
    assertThat(numbers(second)).containsExactly(1);
    assertThat(second.header("Link"))
        .isEqualTo("<" + url + "1>; rel=\"prev\", <" + url + "1>; rel=\"first\"");
  }

  /** Anyone may list a public repository's issues. */
  @Test
  void anonymously() {
    assertThat(numbers(api().get(repo + "/issues"))).containsExactly(4, 3, 2);
    assertGitHubError(api().get(repo + "x/issues"), 404, "Not Found");
  }

  private void create(Token author, String body) {
    Api.Response created = api().post(repo + "/issues", body, bearer(author));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
  }

  private List<Integer> numbers(String query) {
    return numbers(api().get(repo + "/issues" + query, owner));
  }

  private static List<Integer> numbers(Api.Response response) {
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    JsonNode issues = response.json();
    return issues.valueStream().map(issue -> issue.get("number").asInt()).toList();
  }
}
