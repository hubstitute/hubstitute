package eu.vnagy.hubstitute.server.issues;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHCommentAuthorAssociation;
import org.kohsuke.github.GHDirection;
import org.kohsuke.github.GHFileNotFoundException;
import org.kohsuke.github.GHIssue;
import org.kohsuke.github.GHIssueComment;
import org.kohsuke.github.GHIssueQueryBuilder;
import org.kohsuke.github.GHIssueState;
import org.kohsuke.github.GHIssueStateReason;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GitHub;

/**
 * Phase 5's "done when" (DESIGN.md §12): issues and comments through a real client, {@code
 * hub4j/github-api}, with a hubstitute token, including list filters and pagination that follows
 * {@code Link} headers.
 */
class IssuesClientTest extends IntegrationTest {

  private String login;
  private String memberLogin;
  private GHRepository repo;
  private GHRepository asMember;

  @BeforeEach
  void setUp() throws Exception {
    Bootstrap bootstrap = new Bootstrap(api());
    Token owner = bootstrap.loggedInUser("owner");
    login = bootstrap.login(owner);
    String org = bootstrap.organization("octo-org", login);
    memberLogin = bootstrap.login(bootstrap.loggedInUser("member"));
    bootstrap.addMember(org, memberLogin, "member");
    api().post("/orgs/" + org + "/repos", json("name", "example-repo"), bearer(owner));
    GitHub github = githubWithOAuthToken(bootstrap.tokenFor(login, "repo"));
    repo = github.getRepository(org + "/example-repo");
    asMember =
        githubWithOAuthToken(bootstrap.tokenFor(memberLogin, "repo"))
            .getRepository(org + "/example-repo");
  }

  @Test
  void issueLifecycle() throws Exception {
    GHIssue issue =
        repo.createIssue("Widgets crash").body("Steps: …").assignee(memberLogin).create();

    assertThat(issue.getNumber()).isEqualTo(1);
    assertThat(issue.getState()).isEqualTo(GHIssueState.OPEN);
    assertThat(issue.getUser().getLogin()).isEqualTo(login);
    assertThat(issue.getAssignees()).extracting(u -> u.getLogin()).containsExactly(memberLogin);
    assertThat(issue.isPullRequest()).isFalse();

    issue.setTitle("Widgets crash on start");
    issue.setBody("Steps: start it");
    GHIssueComment comment = asMember.getIssue(1).comment("Can't reproduce");
    assertThat(comment.getAuthorAssociation()).isEqualTo(GHCommentAuthorAssociation.MEMBER);
    comment.update("Can reproduce");
    issue.comment("Thanks");

    GHIssue read = repo.getIssue(1);
    assertThat(read.getTitle()).isEqualTo("Widgets crash on start");
    assertThat(read.getBody()).isEqualTo("Steps: start it");
    assertThat(read.getCommentsCount()).isEqualTo(2);
    assertThat(read.getComments())
        .extracting(GHIssueComment::getBody)
        .containsExactly("Can reproduce", "Thanks");

    read.close(GHIssueStateReason.NOT_PLANNED);
    GHIssue closed = repo.getIssue(1);
    assertThat(closed.getState()).isEqualTo(GHIssueState.CLOSED);
    assertThat(closed.getStateReason()).isEqualTo(GHIssueStateReason.NOT_PLANNED);
    assertThat(closed.getClosedBy().getLogin()).isEqualTo(login);
    assertThat(closed.getClosedAt()).isNotNull();

    closed.reopen();
    assertThat(repo.getIssue(1).getState()).isEqualTo(GHIssueState.OPEN);

    comment.delete();
    assertThat(repo.getIssue(1).listComments().toList())
        .extracting(GHIssueComment::getBody)
        .containsExactly("Thanks");
    assertThatThrownBy(() -> repo.getIssue(2)).isInstanceOf(GHFileNotFoundException.class);
  }

  /** The client follows {@code Link} headers through the pages, with the filters applied. */
  @Test
  void listing() throws Exception {
    for (int i = 1; i <= 7; i++) {
      GHRepository author = i % 2 == 0 ? asMember : repo;
      author.createIssue("issue " + i).create();
    }
    repo.getIssue(3).close();

    List<GHIssue> open = repo.queryIssues().state(GHIssueState.OPEN).pageSize(2).list().toList();
    assertThat(open).extracting(GHIssue::getNumber).containsExactly(7, 6, 5, 4, 2, 1);

    List<GHIssue> all =
        repo.queryIssues()
            .state(GHIssueState.ALL)
            .direction(GHDirection.ASC)
            .sort(GHIssueQueryBuilder.Sort.CREATED)
            .pageSize(3)
            .list()
            .toList();
    assertThat(all).extracting(GHIssue::getNumber).containsExactly(1, 2, 3, 4, 5, 6, 7);

    assertThat(repo.queryIssues().creator(memberLogin).pageSize(1).list().toList())
        .extracting(GHIssue::getNumber)
        .containsExactly(6, 4, 2);
    assertThat(repo.getIssues(GHIssueState.CLOSED))
        .extracting(GHIssue::getNumber)
        .containsExactly(3);
    assertThat(
            repo.queryIssues()
                .state(GHIssueState.ALL)
                .since(Date.from(Instant.parse("2999-01-01T00:00:00Z")))
                .list()
                .toList())
        .isEmpty();
    assertThat(asMember.getOwner().getRepository("example-repo").getOpenIssueCount()).isEqualTo(6);
  }
}
