package eu.vnagy.hubstitute.server.pulls;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.LocalGit.token;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.transport.RefSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHIssueState;
import org.kohsuke.github.GHPullRequest;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.HttpException;

/**
 * Phase 6's "done when" (DESIGN.md §12): a pull request from a pushed branch is merged through the
 * API by each method, with {@code hub4j/github-api}; the result is seen over git; a conflicting
 * pull request reports non-mergeable and refuses to merge.
 */
class PullRequestsClientTest extends IntegrationTest {

  private String url;
  private String pat;
  private GHRepository repo;
  private LocalGit local;

  @BeforeEach
  void setUp() throws Exception {
    Bootstrap bootstrap = new Bootstrap(api());
    Token owner = bootstrap.loggedInUser("owner");
    String login = bootstrap.login(owner);
    api().post("/user/repos", json("name", "example-repo"), bearer(owner));
    pat = bootstrap.tokenFor(login, "repo");
    url = baseUrl() + "/" + login + "/example-repo.git";
    repo = githubWithOAuthToken(pat).getRepository(login + "/example-repo");
    local = LocalGit.init();
    local.commit("README.md", "# Example\n", "Initial commit");
    local.push(url, token(pat), "refs/heads/main:refs/heads/main");
  }

  @AfterEach
  void tearDown() {
    local.close();
  }

  @Test
  void mergeCommit() throws Exception {
    branch("feature", "feature.txt", "feature\n", "Add feature");
    GHPullRequest pr = repo.createPullRequest("Add feature", "feature", "main", "Adds it");

    assertThat(pr.getNumber()).isEqualTo(1);
    assertThat(pr.getMergeable()).isTrue();
    assertThat(pr.getMergeableState()).isEqualTo("clean");
    assertThat(pr.getHead().getRef()).isEqualTo("feature");
    assertThat(pr.getBase().getRef()).isEqualTo("main");
    assertThat(pr.getCommits()).isEqualTo(1);
    assertThat(pr.getChangedFiles()).isEqualTo(1);
    String head = pr.getHead().getSha();

    pr.merge("Merging", head, GHPullRequest.MergeMethod.MERGE);

    GHPullRequest merged = repo.getPullRequest(1);
    assertThat(merged.isMerged()).isTrue();
    assertThat(merged.getState()).isEqualTo(GHIssueState.CLOSED);
    assertThat(merged.getMergedBy().getLogin()).isEqualTo(repo.getOwnerName());
    RevCommit tip = fetchMain();
    assertThat(tip.getParentCount()).isEqualTo(2);
    assertThat(tip.getParent(1).name()).isEqualTo(head);
    assertThat(tip.getFullMessage())
        .isEqualTo("Merge pull request #1 from " + repo.getFullName() + "/feature\n\nMerging");
    assertThat(Files.readString(local.directory().resolve("feature.txt"))).isEqualTo("feature\n");
  }

  @Test
  void squash() throws Exception {
    branch("feature", "a.txt", "a\n", "Add a");
    local.commit("b.txt", "b\n", "Add b");
    local.push(url, token(pat), "refs/heads/feature:refs/heads/feature");
    GHPullRequest pr = repo.createPullRequest("Add a and b", "feature", "main", null);

    pr.merge(null, null, GHPullRequest.MergeMethod.SQUASH);

    RevCommit tip = fetchMain();
    assertThat(tip.getParentCount()).isEqualTo(1);
    assertThat(tip.getFullMessage()).isEqualTo("Add a and b (#1)\n\n* Add a\n\n* Add b");
    assertThat(local.directory().resolve("a.txt")).exists();
    assertThat(local.directory().resolve("b.txt")).exists();
  }

  @Test
  void rebase() throws Exception {
    branch("feature", "a.txt", "a\n", "Add a");
    local.commit("b.txt", "b\n", "Add b");
    local.push(url, token(pat), "refs/heads/feature:refs/heads/feature");
    local.checkout("main");
    local.commit("main.txt", "main\n", "Meanwhile on main");
    local.push(url, token(pat), "refs/heads/main:refs/heads/main");
    GHPullRequest pr = repo.createPullRequest("Add a and b", "feature", "main", null);
    assertThat(pr.getMergeableState()).isEqualTo("clean");

    pr.merge(null, null, GHPullRequest.MergeMethod.REBASE);

    RevCommit tip = fetchMain();
    List<String> messages = new ArrayList<>();
    for (RevCommit commit : local.git().log().setMaxCount(4).call()) {
      messages.add(commit.getShortMessage());
    }
    assertThat(messages).containsExactly("Add b", "Add a", "Meanwhile on main", "Initial commit");
    assertThat(tip.getParentCount()).isEqualTo(1);
    assertThat(repo.getPullRequest(1).isMerged()).isTrue();
  }

  @Test
  void conflicts() throws Exception {
    branch("feature", "README.md", "# Feature\n", "Change the readme");
    local.checkout("main");
    local.commit("README.md", "# Main\n", "Change it differently");
    local.push(url, token(pat), "refs/heads/main:refs/heads/main");
    GHPullRequest pr = repo.createPullRequest("Conflicting", "feature", "main", null);

    assertThat(pr.getMergeable()).isFalse();
    assertThat(pr.getMergeableState()).isEqualTo("dirty");
    assertThatThrownBy(() -> pr.merge("Try"))
        .isInstanceOfSatisfying(
            HttpException.class, e -> assertThat(e.getResponseCode()).isEqualTo(405));
    assertThat(repo.getPullRequest(1).isMerged()).isFalse();
  }

  @Test
  void listAndClose() throws Exception {
    branch("one", "one.txt", "1\n", "One");
    local.checkout("main");
    branch("two", "two.txt", "2\n", "Two");
    repo.createPullRequest("One", "one", "main", null);
    GHPullRequest two = repo.createPullRequest("Two", "two", "main", null);

    two.close();

    assertThat(repo.getPullRequests(GHIssueState.OPEN))
        .extracting(GHPullRequest::getTitle)
        .containsExactly("One");
    assertThat(repo.getPullRequests(GHIssueState.ALL)).hasSize(2);
    assertThat(repo.getIssue(1).isPullRequest()).isTrue();
  }

  private void branch(String name, String path, String content, String message) throws Exception {
    local.checkoutNewBranch(name);
    local.commit(path, content, message);
    local.push(url, token(pat), "refs/heads/" + name + ":refs/heads/" + name);
  }

  /** Fetches main, checks it out, and returns its tip. */
  private RevCommit fetchMain() throws Exception {
    local.checkout("main");
    local
        .git()
        .fetch()
        .setRemote(url)
        .setRefSpecs(new RefSpec("+refs/heads/main:refs/remotes/hubstitute/main"))
        .setCredentialsProvider(token(pat))
        .call();
    local.git().reset().setMode(ResetCommand.ResetType.HARD).setRef("hubstitute/main").call();
    return local.git().log().setMaxCount(1).call().iterator().next();
  }
}
