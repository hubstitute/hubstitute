package eu.vnagy.hubstitute.server.gitdata;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.LocalGit.token;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.util.Date;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHCommit;
import org.kohsuke.github.GHFileNotFoundException;
import org.kohsuke.github.GHRef;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GHTree;
import org.kohsuke.github.HttpException;
import tools.jackson.databind.JsonNode;

/**
 * The Git Data API through a real client: blob, tree, commit, then move the branch, as clients do
 * to commit without a working copy. This is phase 4's "done when".
 */
class GitDataFlowTest extends IntegrationTest {

  private Token owner;
  private String login;
  private String pat;
  private GHRepository repo;

  @BeforeEach
  void setUp() throws Exception {
    Bootstrap bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    login = bootstrap.login(owner);
    pat = bootstrap.tokenFor(login, "repo");
    api().post("/user/repos", json("name", "example-repo", "auto_init", true), bearer(owner));
    repo = github(owner.serialize()).getRepository(login + "/example-repo");
  }

  @Test
  void blobTreeCommitAndMoveTheBranch() throws Exception {
    GHRef main = repo.getRef("heads/main");
    String parent = main.getObject().getSha();
    String baseTree = repo.getTree("main").getSha();

    String blob = repo.createBlob().textContent("Hello, world\n").create().getSha();
    GHTree tree =
        repo.createTree()
            .baseTree(baseTree)
            .shaEntry("docs/hello.txt", blob, false)
            .add("run.sh", "#!/bin/sh\necho hi\n", true)
            .create();
    GHCommit commit =
        repo.createCommit()
            .message("Add docs and a script")
            .tree(tree.getSha())
            .parent(parent)
            .author("Alice", "alice@example.com", Date.from(LocalGit.AUTHOR.getWhenAsInstant()))
            .create();
    main.updateTo(commit.getSHA1());

    assertThat(repo.getRef("heads/main").getObject().getSha()).isEqualTo(commit.getSHA1());
    assertThat(tree.getEntry("README.md")).isNotNull();
    assertThat(tree.getEntry("docs").getType()).isEqualTo("tree");
    assertThat(tree.getEntry("run.sh").getMode()).isEqualTo("100755");
    try (LocalGit clone = LocalGit.cloneFrom(repo.getHttpTransportUrl(), token(pat))) {
      assertThat(clone.directory().resolve("docs/hello.txt")).hasContent("Hello, world");
      assertThat(clone.directory().resolve("README.md")).exists();
      assertThat(clone.directory().resolve("run.sh")).isExecutable();
      assertThat(clone.git().log().call().iterator().next().getFullMessage())
          .isEqualTo("Add docs and a script");
    }
  }

  /**
   * A client that read the branch before someone else moved it can't move it back: GitHub's {@code
   * 422 Update is not a fast forward}. With {@code force} it can.
   */
  @Test
  void staleRefUpdatesFail() throws Exception {
    GHRef main = repo.getRef("heads/main");
    String first = main.getObject().getSha();
    String tree = repo.getTree("main").getSha();
    String second = commit("Second", tree, first);
    String sibling = commit("Sibling of second", tree, first);
    main.updateTo(second);

    assertThatThrownBy(() -> main.updateTo(sibling))
        .isInstanceOfSatisfying(
            HttpException.class,
            e -> {
              assertThat(e.getResponseCode()).isEqualTo(422);
              assertThat(e.getMessage()).contains("Update is not a fast forward");
            });
    assertThat(repo.getRef("heads/main").getObject().getSha()).isEqualTo(second);

    main.updateTo(sibling, true);
    assertThat(repo.getRef("heads/main").getObject().getSha()).isEqualTo(sibling);
  }

  @Test
  void refsThroughTheClient() throws Exception {
    String sha = repo.getRef("heads/main").getObject().getSha();

    GHRef feature = repo.createRef("refs/heads/feature/a", sha);

    assertThat(feature.getRef()).isEqualTo("refs/heads/feature/a");
    assertThat(feature.getObject().getType()).isEqualTo("commit");
    assertThat(repo.getRefs("heads"))
        .extracting(GHRef::getRef)
        .containsExactly("refs/heads/feature/a", "refs/heads/main");
    assertThat(repo.getRefs()).hasSize(2);
    assertThat(repo.getBranches()).containsOnlyKeys("feature/a", "main");
    repo.getRef("heads/feature/a").delete();
    assertThatThrownBy(() -> repo.getRef("heads/feature/a"))
        .isInstanceOf(GHFileNotFoundException.class);
  }

  /** Changes made through the API count as pushes. */
  @Test
  void refChangesArePushes() throws Exception {
    JsonNode before = api().get("/repos/" + login + "/example-repo", owner).json();
    String sha = repo.getRef("heads/main").getObject().getSha();

    repo.createRef("refs/heads/feature", sha);

    JsonNode after = api().get("/repos/" + login + "/example-repo", owner).json();
    assertThat(after.get("pushed_at").asString())
        .isGreaterThanOrEqualTo(before.get("pushed_at").asString());
  }

  private String commit(String message, String tree, String parent) throws Exception {
    return repo.createCommit().message(message).tree(tree).parent(parent).create().getSHA1();
  }
}
