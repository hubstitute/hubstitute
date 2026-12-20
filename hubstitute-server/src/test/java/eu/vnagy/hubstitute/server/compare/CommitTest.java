package eu.vnagy.hubstitute.server.compare;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubErrorWithoutStatus;
import static eu.vnagy.hubstitute.server.testsupport.LocalGit.token;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.nio.file.Files;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHCommit;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /repos/{owner}/{repo}/commits/{ref}}: a commit, by SHA, branch or tag, with what it
 * changed: its files and stats, from its first parent (from nothing for a root commit).
 */
class CommitTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token owner;
  private String login;
  private String repo;
  private String first;
  private String second;
  private String pat;

  @BeforeEach
  void setUp() throws Exception {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    login = bootstrap.login(owner);
    pat = bootstrap.tokenFor(login, "repo");
    api().post("/user/repos", json("name", "example-repo"), bearer(owner));
    repo = "/repos/" + login + "/example-repo";
    String url = baseUrl() + "/" + login + "/example-repo.git";
    try (LocalGit local = LocalGit.init()) {
      first =
          local.commitChanges(
              "First",
              dir -> {
                Files.writeString(dir.resolve("README.md"), "# Readme\nSome text\n");
                Files.writeString(dir.resolve("old.txt"), "one\ntwo\nthree\nfour\n");
                Files.writeString(dir.resolve("gone.txt"), "gone\n");
              });
      second =
          local.commitChanges(
              "Second\n\nWith a body.",
              dir -> {
                Files.writeString(dir.resolve("README.md"), "# Readme\nOther text\nMore\n");
                Files.move(dir.resolve("old.txt"), dir.resolve("new.txt"));
                Files.delete(dir.resolve("gone.txt"));
                Files.writeString(dir.resolve("added.txt"), "added\n");
              });
      local.push(url, token(pat), "refs/heads/*:refs/heads/*");
    }
    api().post(repo + "/git/refs", json("ref", "refs/tags/v1", "sha", first), bearer(owner));
  }

  @Test
  void aCommitWithWhatItChanged() {
    Api.Response response = api().get(repo + "/commits/" + second, owner);

    assertThat(response.status()).as(response.body()).isEqualTo(200);
    JsonNode commit = response.json();
    assertThat(commit.get("sha").asString()).isEqualTo(second);
    assertThat(commit.get("url").asString()).isEqualTo(baseUrl() + repo + "/commits/" + second);
    assertThat(commit.get("html_url").asString())
        .isEqualTo(baseUrl() + "/" + login + "/example-repo/commit/" + second);
    assertThat(commit.get("commit").get("message").asString()).isEqualTo("Second\n\nWith a body.");
    JsonNode tree = api().get(repo + "/git/commits/" + second, owner).json().get("tree");
    assertThat(commit.get("commit").get("tree").get("sha").asString())
        .isEqualTo(tree.get("sha").asString());
    assertThat(commit.get("parents").valueStream().map(p -> p.get("sha").asString()))
        .containsExactly(first);
    assertThat(commit.get("files").valueStream())
        .extracting(
            f -> f.get("filename").asString(),
            f -> f.get("status").asString(),
            f -> f.get("additions").asInt(),
            f -> f.get("deletions").asInt(),
            f -> f.get("changes").asInt())
        .containsExactlyInAnyOrder(
            tuple("README.md", "modified", 2, 1, 3),
            tuple("added.txt", "added", 1, 0, 1),
            tuple("gone.txt", "removed", 0, 1, 1),
            tuple("new.txt", "renamed", 0, 0, 0));
    JsonNode renamed =
        commit
            .get("files")
            .valueStream()
            .filter(f -> f.get("filename").asString().equals("new.txt"))
            .findFirst()
            .orElseThrow();
    assertThat(renamed.get("previous_filename").asString()).isEqualTo("old.txt");
    assertThat(commit.get("stats").get("additions").asInt()).isEqualTo(3);
    assertThat(commit.get("stats").get("deletions").asInt()).isEqualTo(2);
    assertThat(commit.get("stats").get("total").asInt()).isEqualTo(5);
  }

  /** A root commit changed every file it has, from nothing. */
  @Test
  void aRootCommitAddsItsFiles() {
    JsonNode commit = api().get(repo + "/commits/" + first, owner).json();

    assertThat(commit.get("parents")).isEmpty();
    assertThat(commit.get("files").valueStream())
        .extracting(f -> f.get("filename").asString(), f -> f.get("status").asString())
        .containsExactlyInAnyOrder(
            tuple("README.md", "added"), tuple("gone.txt", "added"), tuple("old.txt", "added"));
    assertThat(commit.get("stats").get("additions").asInt()).isEqualTo(7);
  }

  @Test
  void byBranchTagOrShortSha() {
    assertThat(sha("main")).isEqualTo(second);
    assertThat(sha("v1")).isEqualTo(first);
    assertThat(sha(second.substring(0, 7))).isEqualTo(second);
  }

  /** What a client does to commit over a branch's tip: its tree, from the commit. */
  @Test
  void throughTheClient() throws Exception {
    GHCommit commit =
        github(owner.serialize()).getRepository(login + "/example-repo").getCommit(second);

    assertThat(commit.getSHA1()).isEqualTo(second);
    assertThat(commit.getTree().getSha())
        .isEqualTo(
            api()
                .get(repo + "/git/commits/" + second, owner)
                .json()
                .get("tree")
                .get("sha")
                .asString());
    assertThat(commit.getParentSHA1s()).containsExactly(first);
    assertThat(commit.listFiles().toList()).hasSize(4);
  }

  /** With {@code page} or {@code per_page}: a page of the files. */
  @Test
  void pagination() {
    Api.Response firstPage = api().get(repo + "/commits/" + second + "?per_page=3", owner);
    Api.Response secondPage = api().get(repo + "/commits/" + second + "?per_page=3&page=2", owner);

    assertThat(firstPage.json().get("files")).hasSize(3);
    assertThat(firstPage.header("Link")).contains("rel=\"next\"").contains("page=2");
    assertThat(secondPage.json().get("files")).hasSize(1);
    assertThat(secondPage.json().get("sha").asString()).isEqualTo(second);
    assertThat(api().get(repo + "/commits/" + second, owner).header("Link")).isNull();
  }

  /** As GitHub documents: at most 300 files without pagination, all of them with it. */
  @Test
  void manyFiles() throws Exception {
    String many;
    try (LocalGit local = LocalGit.init()) {
      many =
          local.commitChanges(
              "Many",
              dir -> {
                for (int i = 0; i < 301; i++) {
                  Files.writeString(dir.resolve("file-" + i + ".txt"), i + "\n");
                }
              });
      local.push(baseUrl() + "/" + login + "/example-repo.git", token(pat), "HEAD:refs/heads/many");
    }

    JsonNode commit = api().get(repo + "/commits/" + many, owner).json();
    Api.Response lastPage = api().get(repo + "/commits/" + many + "?page=11", owner);

    assertThat(commit.get("files")).hasSize(300);
    assertThat(commit.get("stats").get("additions").asInt()).isEqualTo(301);
    assertThat(lastPage.json().get("files")).hasSize(1);
    assertThat(lastPage.json().get("files").get(0).get("filename").asString())
        .isEqualTo("file-99.txt");
  }

  /**
   * GitHub answers what isn't a commit with a {@code 422} (without {@code status}, as every 422),
   * and an unknown repository with 404.
   */
  @Test
  void unknownCommits() {
    String missing = "0123456789abcdef0123456789abcdef01234567";
    assertGitHubErrorWithoutStatus(
        api().get(repo + "/commits/" + missing, owner), 422, "No commit found for SHA: " + missing);
    assertGitHubErrorWithoutStatus(
        api().get(repo + "/commits/nothing", owner), 422, "No commit found for SHA: nothing");
    assertGitHubError(
        api().get("/repos/" + login + "/nothing/commits/main", owner), 404, "Not Found");
  }

  /** Anyone may read a public repository's commits; nobody but its members a private one's. */
  @Test
  void access() {
    Token stranger = bootstrap.loggedInUser("stranger");
    assertThat(api().get(repo + "/commits/main").status()).isEqualTo(200);
    api().patch(repo, json("private", true), bearer(owner));

    assertGitHubError(api().get(repo + "/commits/main", stranger), 404, "Not Found");
    assertGitHubError(api().get(repo + "/commits/main"), 404, "Not Found");
  }

  private String sha(String ref) {
    Api.Response response = api().get(repo + "/commits/" + ref, owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json().get("sha").asString();
  }
}
