package eu.vnagy.hubstitute.server.compare;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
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
import org.kohsuke.github.GHCompare;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /repos/{owner}/{repo}/compare/{base}...{head}}: the commits {@code head} has that
 * {@code base} hasn't, oldest first, and the files changed from the merge base to {@code head}.
 */
class CompareTest extends IntegrationTest {

  private static final String OLD = "line one\nline two\nline three\nline four\nline five\n";

  private Bootstrap bootstrap;
  private Token owner;
  private String login;
  private String repo;
  private String url;
  private String pat;
  private String first;
  private String second;
  private String third;
  private String onMain;

  @BeforeEach
  void setUp() throws Exception {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    login = bootstrap.login(owner);
    pat = bootstrap.tokenFor(login, "repo");
    api().post("/user/repos", json("name", "example-repo"), bearer(owner));
    repo = "/repos/" + login + "/example-repo";
    url = baseUrl() + "/" + login + "/example-repo.git";
    try (LocalGit local = LocalGit.init()) {
      first =
          local.commitChanges(
              "First",
              dir -> {
                Files.writeString(dir.resolve("README.md"), "# Readme\nSome text\n");
                Files.writeString(dir.resolve("old.txt"), OLD);
                Files.writeString(dir.resolve("gone.txt"), "gone\n");
                Files.write(dir.resolve("image.bin"), new byte[] {0, 1, 2, 3});
              });
      local.checkoutNewBranch("feature");
      second =
          local.commitChanges(
              "Second",
              dir -> {
                Files.writeString(dir.resolve("README.md"), "# Readme\nOther text\nMore\n");
                Files.move(dir.resolve("old.txt"), dir.resolve("new.txt"));
                Files.delete(dir.resolve("gone.txt"));
                Files.writeString(dir.resolve("added.txt"), "added\n");
                Files.write(dir.resolve("image.bin"), new byte[] {0, 1, 2, 4});
              });
      third = local.commit("third.txt", "third\n", "Third");
      local.checkout("main");
      onMain = local.commit("main.txt", "main\n", "On main");
      local.push(url, token(pat), "refs/heads/*:refs/heads/*");
    }
  }

  @Test
  void divergedBranches() {
    Api.Response response = api().get(repo + "/compare/main...feature", owner);

    assertThat(response.status()).as(response.body()).isEqualTo(200);
    JsonNode comparison = response.json();
    assertThat(comparison.get("status").asString()).isEqualTo("diverged");
    assertThat(comparison.get("ahead_by").asInt()).isEqualTo(2);
    assertThat(comparison.get("behind_by").asInt()).isEqualTo(1);
    assertThat(comparison.get("total_commits").asInt()).isEqualTo(2);
    assertThat(comparison.get("base_commit").get("sha").asString()).isEqualTo(onMain);
    assertThat(comparison.get("merge_base_commit").get("sha").asString()).isEqualTo(first);
    assertThat(comparison.get("commits").valueStream().map(c -> c.get("sha").asString()))
        .containsExactly(second, third);
    assertThat(comparison.get("url").asString())
        .isEqualTo(baseUrl() + repo + "/compare/main...feature");
    String html = baseUrl() + "/" + login + "/example-repo/compare/main...feature";
    assertThat(comparison.get("html_url").asString()).isEqualTo(html);
    assertThat(comparison.get("diff_url").asString()).isEqualTo(html + ".diff");
    assertThat(comparison.get("patch_url").asString()).isEqualTo(html + ".patch");
    assertThat(comparison.get("permalink_url").asString())
        .endsWith("/compare/" + login + ":" + onMain + "..." + login + ":" + third);
    assertThat(response.header("Link")).isNull();
  }

  /** The files from the merge base to {@code head}, with renames detected. */
  @Test
  void changedFiles() {
    JsonNode files = api().get(repo + "/compare/main...feature", owner).json().get("files");

    assertThat(files.valueStream())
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
            tuple("image.bin", "modified", 0, 0, 0),
            tuple("new.txt", "renamed", 0, 0, 0),
            tuple("third.txt", "added", 1, 0, 1));
    JsonNode readme = file(files, "README.md");
    assertThat(readme.get("patch").asString())
        .isEqualTo("@@ -1,2 +1,3 @@\n # Readme\n-Some text\n+Other text\n+More");
    assertThat(readme.get("blob_url").asString())
        .isEqualTo(baseUrl() + "/" + login + "/example-repo/blob/" + third + "/README.md");
    assertThat(readme.get("raw_url").asString()).contains("/raw/" + third + "/README.md");
    assertThat(readme.get("contents_url").asString())
        .isEqualTo(baseUrl() + repo + "/contents/README.md?ref=" + third);
    assertThat(file(files, "new.txt").get("previous_filename").asString()).isEqualTo("old.txt");
    assertThat(file(files, "new.txt").has("patch")).isFalse();
    assertThat(file(files, "image.bin").has("patch")).isFalse();
    assertThat(file(files, "gone.txt").get("sha").asString()).isNotEmpty();
  }

  @Test
  void aheadBehindAndIdentical() {
    assertThat(status(first + "..." + "feature")).isEqualTo("ahead");
    assertThat(status("feature..." + first)).isEqualTo("behind");
    assertThat(status("main...main")).isEqualTo("identical");
    JsonNode identical = api().get(repo + "/compare/main...main", owner).json();
    assertThat(identical.get("commits")).isEmpty();
    assertThat(identical.get("files")).isEmpty();
  }

  /** {@code OWNER:REF} names a ref in a repository of the network; hubstitute has no forks. */
  @Test
  void ownerPrefixes() {
    assertThat(status(login + ":main..." + login.toUpperCase() + ":feature")).isEqualTo("diverged");
    assertGitHubError(
        api().get(repo + "/compare/someone-else:main...feature", owner), 404, "Not Found");
  }

  @Test
  void unknownComparisons() {
    assertGitHubError(api().get(repo + "/compare/main..feature", owner), 404, "Not Found");
    assertGitHubError(api().get(repo + "/compare/main...nothing", owner), 404, "Not Found");
    assertGitHubError(api().get(repo + "/compare/nothing...main", owner), 404, "Not Found");
    String missing = "0123456789abcdef0123456789abcdef01234567";
    assertGitHubError(api().get(repo + "/compare/main..." + missing, owner), 404, "Not Found");
  }

  @Test
  void noCommonAncestor() {
    String tree =
        api().get(repo + "/git/commits/" + first, owner).json().get("tree").get("sha").asString();
    String root =
        api()
            .post(repo + "/git/commits", json("message", "Unrelated", "tree", tree), bearer(owner))
            .json()
            .get("sha")
            .asString();

    assertGitHubError(
        api().get(repo + "/compare/main..." + root, owner),
        404,
        "No common ancestor between main and " + root + ".");
  }

  /** With {@code page} or {@code per_page}: a page of the commits, and files on the first only. */
  @Test
  void pagination() {
    Api.Response firstPage = api().get(repo + "/compare/main...feature?per_page=1", owner);
    Api.Response secondPage = api().get(repo + "/compare/main...feature?per_page=1&page=2", owner);

    assertThat(firstPage.json().get("commits").valueStream().map(c -> c.get("sha").asString()))
        .containsExactly(second);
    assertThat(firstPage.json().get("files")).hasSize(6);
    assertThat(firstPage.header("Link")).contains("rel=\"next\"").contains("page=2");
    assertThat(secondPage.json().get("commits").valueStream().map(c -> c.get("sha").asString()))
        .containsExactly(third);
    assertThat(secondPage.json().get("files")).isEmpty();
    assertThat(secondPage.json().get("total_commits").asInt()).isEqualTo(2);
    assertThat(api().get(repo + "/compare/main...feature?page=1", owner).header("Link")).isNull();
  }

  /** GitHub's documentation: at most 300 files. */
  @Test
  void atMost300Files() throws Exception {
    try (LocalGit local = LocalGit.cloneFrom(url, token(pat))) {
      local.checkoutNewBranch("many");
      local.commitChanges(
          "Many files",
          dir -> {
            for (int i = 0; i < 301; i++) {
              Files.writeString(dir.resolve("file-" + i + ".txt"), i + "\n");
            }
          });
      local.push(url, token(pat), "refs/heads/many:refs/heads/many");
    }

    assertThat(api().get(repo + "/compare/main...many", owner).json().get("files")).hasSize(300);
  }

  /** GitHub's documentation: without pagination, the last 250 commits. */
  @Test
  void atMost250CommitsWithoutPagination() throws Exception {
    String last;
    try (LocalGit local = LocalGit.cloneFrom(url, token(pat))) {
      local.checkoutNewBranch("long");
      for (int i = 0; i < 251; i++) {
        local.commit("counter.txt", i + "\n", "Commit " + i);
      }
      last = local.git().getRepository().resolve("HEAD").name();
      local.push(url, token(pat), "refs/heads/long:refs/heads/long");
    }

    JsonNode comparison = api().get(repo + "/compare/main...long", owner).json();

    assertThat(comparison.get("total_commits").asInt()).isEqualTo(251);
    assertThat(comparison.get("commits")).hasSize(250);
    assertThat(comparison.get("commits").get(249).get("sha").asString()).isEqualTo(last);
    assertThat(comparison.get("commits").get(0).get("commit").get("message").asString())
        .isEqualTo("Commit 1");
  }

  @Test
  void throughTheClient() throws Exception {
    GHCompare compare =
        github(owner.serialize())
            .getRepository(login + "/example-repo")
            .getCompare("main", "feature");

    assertThat(compare.getStatus()).isEqualTo(GHCompare.Status.diverged);
    assertThat(compare.getAheadBy()).isEqualTo(2);
    assertThat(compare.getMergeBaseCommit().getSHA1()).isEqualTo(first);
  }

  /** Anyone may compare in a public repository; nobody but its members in a private one. */
  @Test
  void access() {
    Token stranger = bootstrap.loggedInUser("stranger");
    api().patch(repo, json("private", true), bearer(owner));

    assertGitHubError(api().get(repo + "/compare/main...feature", stranger), 404, "Not Found");
  }

  private String status(String basehead) {
    Api.Response response = api().get(repo + "/compare/" + basehead, owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json().get("status").asString();
  }

  private static JsonNode file(JsonNode files, String name) {
    return files
        .valueStream()
        .filter(f -> f.get("filename").asString().equals(name))
        .findFirst()
        .orElseThrow();
  }
}
