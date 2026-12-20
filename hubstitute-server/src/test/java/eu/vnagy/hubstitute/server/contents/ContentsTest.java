package eu.vnagy.hubstitute.server.contents;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubErrorWithoutStatus;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static eu.vnagy.hubstitute.server.testsupport.LocalGit.token;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHContent;
import org.kohsuke.github.GHContentUpdateResponse;
import org.kohsuke.github.GHRepository;
import tools.jackson.databind.JsonNode;

/**
 * The Contents API. Files, directories, symlinks and submodules at a ref, and commits that change
 * one file. {@code download_url} is always {@code null}: hubstitute serves no raw files.
 */
class ContentsTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token owner;
  private String login;
  private String repo;
  private GHRepository client;

  @BeforeEach
  void setUp() throws Exception {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    login = bootstrap.login(owner);
    api().post("/user/repos", json("name", "example-repo", "auto_init", true), bearer(owner));
    repo = "/repos/" + login + "/example-repo";
    client = github(owner.serialize()).getRepository(login + "/example-repo");
  }

  @Test
  void filesThroughTheClient() throws Exception {
    GHContentUpdateResponse created =
        client
            .createContent()
            .path("docs/guide.md")
            .content("# Guide\n")
            .message("Add a guide")
            .commit();

    GHContent file = client.getFileContent("docs/guide.md");
    assertThat(file.getContent()).isEqualTo("# Guide\n");
    assertThat(file.getSha()).isEqualTo(created.getContent().getSha());
    assertThat(created.getCommit().getMessage()).isEqualTo("Add a guide");
    assertThat(client.getDirectoryContent("docs"))
        .extracting(GHContent::getName, GHContent::getType)
        .containsExactly(tuple("guide.md", "file"));

    GHContentUpdateResponse updated = file.update("# Guide, v2\n", "Update the guide");
    assertThat(client.getFileContent("docs/guide.md").getContent()).isEqualTo("# Guide, v2\n");
    assertThat(updated.getCommit().getParentSHA1s()).containsExactly(created.getCommit().getSHA1());

    client.getFileContent("docs/guide.md").delete("Remove the guide");
    assertGitHubError(api().get(repo + "/contents/docs/guide.md", owner), 404, "Not Found");
  }

  @Test
  void aFile() {
    JsonNode file = api().get(repo + "/contents/README.md", owner).json();

    assertThat(file.get("type").asString()).isEqualTo("file");
    assertThat(file.get("encoding").asString()).isEqualTo("base64");
    assertThat(decode(file.get("content").asString())).isEqualTo("# example-repo\n");
    assertThat(file.get("size").asInt()).isEqualTo(15);
    assertThat(file.get("name").asString()).isEqualTo("README.md");
    assertThat(file.get("path").asString()).isEqualTo("README.md");
    String sha = file.get("sha").asString();
    assertThat(file.get("url").asString())
        .isEqualTo(baseUrl() + repo + "/contents/README.md?ref=main");
    assertThat(file.get("git_url").asString()).isEqualTo(baseUrl() + repo + "/git/blobs/" + sha);
    assertThat(file.get("html_url").asString())
        .isEqualTo(baseUrl() + "/" + login + "/example-repo/blob/main/README.md");
    assertThat(file.get("download_url").isNull()).isTrue();
    assertThat(file.get("_links").get("self")).isEqualTo(file.get("url"));
    assertThat(file.get("_links").get("git")).isEqualTo(file.get("git_url"));
    assertThat(file.get("_links").get("html")).isEqualTo(file.get("html_url"));
  }

  /** Directories are lists; without a path, the root directory. */
  @Test
  void directories() {
    put("docs/a%20b.md", "A\n", "Add a");
    put("docs/sub/c.md", "C\n", "Add c");

    JsonNode docs = api().get(repo + "/contents/docs", owner).json();
    assertThat(docs.valueStream())
        .extracting(
            e -> e.get("path").asString(),
            e -> e.get("type").asString(),
            e -> e.get("size").asInt())
        .containsExactly(tuple("docs/a b.md", "file", 2), tuple("docs/sub", "dir", 0));
    assertThat(docs.get(0).get("url").asString()).endsWith("/contents/docs/a%20b.md?ref=main");
    assertThat(docs.get(0).has("content")).isFalse();
    assertThat(docs.get(1).get("git_url").asString()).contains("/git/trees/");
    assertThat(docs.get(1).get("html_url").asString()).contains("/tree/main/docs/sub");

    for (String root : List.of("/contents", "/contents/")) {
      assertThat(
              api().get(repo + root, owner).json().valueStream().map(e -> e.get("name").asString()))
          .containsExactly("README.md", "docs");
    }
  }

  /** {@code ref} is a branch, a tag or a commit SHA; the default branch if absent. */
  @Test
  void atARef() {
    String first =
        api().get(repo + "/branches/main", owner).json().get("commit").get("sha").asString();
    api().post(repo + "/git/refs", json("ref", "refs/tags/v1", "sha", first), bearer(owner));
    put("README.md", "# Changed\n", "Change the readme", sha("README.md"));
    api().post(repo + "/git/refs", json("ref", "refs/heads/old", "sha", first), bearer(owner));

    for (String ref : List.of("v1", "old", first, first.substring(0, 10))) {
      JsonNode file = api().get(repo + "/contents/README.md?ref=" + ref, owner).json();
      assertThat(decode(file.get("content").asString())).as(ref).isEqualTo("# example-repo\n");
      assertThat(file.get("url").asString()).endsWith("?ref=" + ref);
    }
    assertGitHubError(
        api().get(repo + "/contents/README.md?ref=nothing", owner),
        404,
        "No commit found for the ref nothing");
    assertGitHubError(api().get(repo + "/contents/nothing.md", owner), 404, "Not Found");
  }

  @Test
  void emptyRepositories() {
    api().post("/user/repos", json("name", "empty-repo"), bearer(owner));

    assertGitHubError(
        api().get("/repos/" + login + "/empty-repo/contents/README.md", owner),
        404,
        "This repository is empty.");
  }

  /**
   * GitHub's documentation: a symlink to a file in the repository is answered with that file;
   * anything else with the symlink.
   */
  @Test
  void symlinks() {
    commitTree(
        List.of(
            Map.of("path", "docs/real.md", "mode", "100644", "content", "Real\n"),
            Map.of("path", "docs/link.md", "mode", "120000", "content", "./real.md"),
            Map.of("path", "up.md", "mode", "120000", "content", "docs/../docs/real.md"),
            Map.of("path", "to-dir", "mode", "120000", "content", "docs"),
            Map.of("path", "outside", "mode", "120000", "content", "../elsewhere"),
            Map.of("path", "absolute", "mode", "120000", "content", "/etc/hosts"),
            Map.of("path", "dangling", "mode", "120000", "content", "nothing.md"),
            Map.of("path", "chain", "mode", "120000", "content", "docs/link.md")));

    JsonNode resolved = api().get(repo + "/contents/docs/link.md", owner).json();
    assertThat(resolved.get("type").asString()).isEqualTo("file");
    assertThat(resolved.get("path").asString()).isEqualTo("docs/real.md");
    assertThat(decode(resolved.get("content").asString())).isEqualTo("Real\n");
    assertThat(api().get(repo + "/contents/up.md", owner).json().get("path").asString())
        .isEqualTo("docs/real.md");
    for (String link : List.of("to-dir", "outside", "absolute", "dangling", "chain")) {
      JsonNode symlink = api().get(repo + "/contents/" + link, owner).json();
      assertThat(symlink.get("type").asString()).as(link).isEqualTo("symlink");
    }
    JsonNode toDir = api().get(repo + "/contents/to-dir", owner).json();
    assertThat(toDir.get("target").asString()).isEqualTo("docs");
    assertThat(toDir.get("size").asInt()).isEqualTo(4);
    assertThat(
            api()
                .get(repo + "/contents/", owner)
                .json()
                .valueStream()
                .filter(e -> e.get("name").asString().equals("to-dir"))
                .findFirst()
                .orElseThrow()
                .get("type")
                .asString())
        .isEqualTo("symlink");
  }

  /** A submodule's URL comes from {@code .gitmodules}; a gitlink without one is not found. */
  @Test
  void submodules() {
    String sha = "a".repeat(40);
    commitTree(
        List.of(
            Map.of(
                "path",
                ".gitmodules",
                "mode",
                "100644",
                "content",
                "[submodule \"lib\"]\n\tpath = lib\n\turl = https://example.com/lib.git\n"),
            Map.of("path", "lib", "mode", "160000", "sha", sha),
            Map.of("path", "unknown", "mode", "160000", "sha", sha)));

    JsonNode submodule = api().get(repo + "/contents/lib", owner).json();
    assertThat(submodule.get("type").asString()).isEqualTo("submodule");
    assertThat(submodule.get("submodule_git_url").asString())
        .isEqualTo("https://example.com/lib.git");
    assertThat(submodule.get("sha").asString()).isEqualTo(sha);
    assertThat(submodule.get("git_url").isNull()).isTrue();
    assertThat(submodule.get("html_url").isNull()).isTrue();
    assertGitHubError(api().get(repo + "/contents/unknown", owner), 404, "Not Found");
    JsonNode listed =
        api()
            .get(repo + "/contents", owner)
            .json()
            .valueStream()
            .filter(e -> e.get("name").asString().equals("lib"))
            .findFirst()
            .orElseThrow();
    assertThat(listed.get("type").asString()).isEqualTo("submodule");
    assertThat(listed.get("git_url").isNull()).isTrue();
  }

  /** Without a valid {@code .gitmodules}, there are no submodules. */
  @Test
  void invalidGitmodules() {
    commitTree(List.of(Map.of("path", "lib", "mode", "160000", "sha", "a".repeat(40))));
    assertGitHubError(api().get(repo + "/contents/lib", owner), 404, "Not Found");

    commitTree(
        List.of(
            Map.of(
                "path",
                ".gitmodules",
                "mode",
                "100644",
                "content",
                "[submodule \"lib\"]\n\tpath = \"lib\n")));
    assertGitHubError(api().get(repo + "/contents/lib", owner), 404, "Not Found");
  }

  @Test
  void createAFile() {
    Api.Response created = put("docs/new.md", "New\n", "Add new.md");

    assertThat(created.status()).isEqualTo(201);
    JsonNode content = created.json().get("content");
    assertThat(content.get("name").asString()).isEqualTo("new.md");
    assertThat(content.get("path").asString()).isEqualTo("docs/new.md");
    assertThat(content.get("size").asInt()).isEqualTo(4);
    assertThat(content.get("type").asString()).isEqualTo("file");
    assertThat(content.get("url").asString()).endsWith("/contents/docs/new.md?ref=main");
    assertThat(content.has("download_url")).isFalse();
    JsonNode commit = created.json().get("commit");
    assertThat(commit.get("message").asString()).isEqualTo("Add new.md");
    assertThat(commit.get("author").get("name").asString()).isEqualTo(login);
    assertThat(commit.get("author").get("email").asString())
        .isEqualTo(login + "@users.noreply.localhost");
    assertThat(commit.get("committer")).isEqualTo(commit.get("author"));
    assertThat(commit.get("url").asString()).contains("/git/commits/");
    assertThat(commit.get("tree").get("url").asString()).contains("/git/trees/");
    assertThat(commit.get("parents").get(0).get("html_url").asString()).contains("/commit/");
    assertThat(commit.get("verification").get("reason").asString()).isEqualTo("unsigned");
    assertThat(api().get(repo + "/branches/main", owner).json().get("commit").get("sha"))
        .isEqualTo(commit.get("sha"));
    // Commits by the noreply address link back to the user.
    assertThat(
            api()
                .get(repo + "/branches/main", owner)
                .json()
                .get("commit")
                .get("author")
                .get("login")
                .asString())
        .isEqualTo(login);
  }

  /** An update keeps the file's mode, so executables stay executable. */
  @Test
  void updateAFile() {
    commitTree(List.of(Map.of("path", "run.sh", "mode", "100755", "content", "echo 1\n")));

    Api.Response updated = put("run.sh", "echo 2\n", "Change run.sh", sha("run.sh"));

    assertThat(updated.status()).isEqualTo(200);
    String tree = updated.json().get("commit").get("tree").get("sha").asString();
    JsonNode entry = api().get(repo + "/git/trees/" + tree, owner).json().get("tree").get(1);
    assertThat(entry.get("path").asString()).isEqualTo("run.sh");
    assertThat(entry.get("mode").asString()).isEqualTo("100755");
  }

  /** GitHub's {@code sha} rules: required for an update, and it must be the file's blob. */
  @Test
  void stalesAndMissingShas() {
    assertGitHubErrorWithoutStatus(
        put("README.md", "x", "m"), 422, "Invalid request.\n\n\"sha\" wasn't supplied.");
    assertGitHubError(
        put("README.md", "x", "m", "0".repeat(40)),
        409,
        "README.md does not match " + "0".repeat(40));
    assertGitHubError(
        put("new.md", "x", "m", "0".repeat(40)), 409, "new.md does not match " + "0".repeat(40));
  }

  @Test
  void otherBranches() {
    String main =
        api().get(repo + "/branches/main", owner).json().get("commit").get("sha").asString();
    api().post(repo + "/git/refs", json("ref", "refs/heads/feature", "sha", main), bearer(owner));

    Api.Response created =
        api()
            .put(
                repo + "/contents/feature.md",
                json("message", "m", "content", base64("F\n"), "branch", "feature"),
                bearer(owner));

    assertThat(created.status()).isEqualTo(201);
    assertThat(created.json().get("content").get("url").asString()).endsWith("?ref=feature");
    assertGitHubError(api().get(repo + "/contents/feature.md", owner), 404, "Not Found");
    assertThat(api().get(repo + "/contents/feature.md?ref=feature", owner).status()).isEqualTo(200);
    assertGitHubError(
        api()
            .put(
                repo + "/contents/x.md",
                json("message", "m", "content", base64("x"), "branch", "nothing"),
                bearer(owner)),
        404,
        "Branch nothing not found");
  }

  /** A file in an empty repository makes its first commit; its branch becomes the default. */
  @Test
  void emptyRepositoriesGetTheirFirstCommit() {
    api().post("/user/repos", json("name", "empty-repo"), bearer(owner));
    String empty = "/repos/" + login + "/empty-repo";

    Api.Response created =
        api()
            .put(
                empty + "/contents/README.md",
                json("message", "First", "content", base64("Hi\n"), "branch", "develop"),
                bearer(owner));

    assertThat(created.status()).isEqualTo(201);
    assertThat(created.json().get("commit").get("parents")).isEmpty();
    assertThat(api().get(empty, owner).json().get("default_branch").asString())
        .isEqualTo("develop");
    assertGitHubError(
        api()
            .send(
                "DELETE",
                empty + "/contents/README.md",
                json("message", "m", "sha", "x"),
                bearer(owner)),
        409,
        "README.md does not match x");
  }

  @Test
  void deletingInAnEmptyRepository() {
    api().post("/user/repos", json("name", "empty-repo"), bearer(owner));

    assertGitHubError(
        api()
            .send(
                "DELETE",
                "/repos/" + login + "/empty-repo/contents/README.md",
                json("message", "m", "sha", "x"),
                bearer(owner)),
        404,
        "Not Found");
  }

  @Test
  void authorAndCommitter() {
    Api.Response created =
        api()
            .put(
                repo + "/contents/a.md",
                json(
                    "message",
                    "m",
                    "content",
                    base64("a"),
                    "committer",
                    Map.of(
                        "name",
                        "Carol",
                        "email",
                        "carol@example.com",
                        "date",
                        "2026-01-02T03:04:05Z")),
                bearer(owner));
    JsonNode commit = created.json().get("commit");
    assertThat(commit.get("committer").get("name").asString()).isEqualTo("Carol");
    assertThat(commit.get("committer").get("date").asString()).isEqualTo("2026-01-02T03:04:05Z");
    assertThat(commit.get("author")).isEqualTo(commit.get("committer"));

    JsonNode both =
        api()
            .put(
                repo + "/contents/b.md",
                json(
                    "message",
                    "m",
                    "content",
                    base64("b"),
                    "author",
                    Map.of(
                        "name",
                        "Bob",
                        "email",
                        "bob@example.com",
                        "date",
                        "2026-01-01T00:00:00+01:00")),
                bearer(owner))
            .json()
            .get("commit");
    assertThat(both.get("author").get("name").asString()).isEqualTo("Bob");
    assertThat(both.get("author").get("date").asString()).isEqualTo("2025-12-31T23:00:00Z");
    assertThat(both.get("committer").get("name").asString()).isEqualTo(login);
  }

  @Test
  void invalidChanges() {
    assertValidationFailed(
        api().put(repo + "/contents/a.md", json("content", base64("a")), bearer(owner)),
        "Content",
        "message",
        "missing_field");
    assertValidationFailed(
        api().put(repo + "/contents/a.md", json("message", "m"), bearer(owner)),
        "Content",
        "content",
        "missing_field");
    assertValidationFailed(
        api()
            .put(
                repo + "/contents/a.md",
                json("message", "m", "content", "not base64!"),
                bearer(owner)),
        "Content",
        "content",
        "invalid");
    assertValidationFailed(
        api()
            .put(
                repo + "/contents/a.md",
                json(
                    "message",
                    "m",
                    "content",
                    base64("a"),
                    "committer",
                    Map.of("email", "c@example.com")),
                bearer(owner)),
        "Content",
        "committer.name",
        "missing_field");
    assertValidationFailed(
        api()
            .put(
                repo + "/contents/a.md",
                json("message", "m", "content", base64("a"), "author", Map.of("name", "A")),
                bearer(owner)),
        "Content",
        "author.email",
        "missing_field");
    assertValidationFailed(
        api()
            .put(
                repo + "/contents/a.md",
                json(
                    "message",
                    "m",
                    "content",
                    base64("a"),
                    "author",
                    Map.of("name", "A", "email", "a@example.com", "date", "soon")),
                bearer(owner)),
        "Content",
        "author.date",
        "invalid");
  }

  /** A path must be a file's: not a directory, not below a file, a valid git path. */
  @Test
  void invalidPaths() {
    put("docs/a.md", "A\n", "Add a");

    // Paths with ".." don't get this far: the servlet container refuses them.
    for (String path : List.of("docs", "README.md/inside.md", ".git/config")) {
      assertValidationFailed(put(path, "x", "m"), "Content", "path", "invalid");
    }
    assertValidationFailed(
        api().put(repo + "/contents/", json("message", "m", "content", base64("x")), bearer(owner)),
        "Content",
        "path",
        "invalid");
  }

  @Test
  void deleteAFile() {
    String sha = sha("README.md");

    Api.Response deleted =
        api()
            .send(
                "DELETE",
                repo + "/contents/README.md",
                json(
                    "message",
                    "Remove the readme",
                    "sha",
                    sha,
                    "committer",
                    Map.of("name", "Carol", "email", "carol@example.com"),
                    "author",
                    Map.of("name", "Bob", "email", "bob@example.com")),
                bearer(owner));

    assertThat(deleted.status()).isEqualTo(200);
    assertThat(deleted.json().get("content").isNull()).isTrue();
    assertThat(deleted.json().get("commit").get("author").get("name").asString()).isEqualTo("Bob");
    assertThat(deleted.json().get("commit").get("committer").get("name").asString())
        .isEqualTo("Carol");
    assertThat(api().get(repo + "/contents", owner).json()).isEmpty();
  }

  /** The parameters of a DELETE may be in the query string, as {@code hub4j} sends them. */
  @Test
  void deleteWithQueryParameters() {
    String sha = sha("README.md");

    Api.Response deleted =
        api()
            .delete(
                repo + "/contents/README.md?message=Remove&sha=" + sha + "&branch=main",
                bearer(owner));

    assertThat(deleted.status()).isEqualTo(200);
    assertThat(deleted.json().get("commit").get("message").asString()).isEqualTo("Remove");
  }

  @Test
  void invalidDeletes() {
    put("docs/a.md", "A\n", "Add a");
    String sha = sha("README.md");

    assertValidationFailed(
        delete("README.md", json("sha", sha)), "Content", "message", "missing_field");
    assertValidationFailed(
        delete("README.md", json("message", "m")), "Content", "sha", "missing_field");
    assertGitHubError(
        delete("README.md", json("message", "m", "sha", "0".repeat(40))),
        409,
        "README.md does not match " + "0".repeat(40));
    assertGitHubError(delete("nothing.md", json("message", "m", "sha", sha)), 404, "Not Found");
    assertGitHubError(delete("docs", json("message", "m", "sha", sha)), 404, "Not Found");
    assertValidationFailed(
        delete("README.md", json("message", "m", "sha", sha, "committer", Map.of("name", "C"))),
        "Content",
        "committer.email",
        "missing_field");
    assertValidationFailed(
        delete(
            "README.md",
            json("message", "m", "sha", sha, "author", Map.of("email", "a@example.com"))),
        "Content",
        "author.name",
        "missing_field");
    assertGitHubError(
        api()
            .send(
                "DELETE",
                repo + "/contents/README.md",
                json("message", "m", "sha", sha, "branch", "nothing"),
                bearer(owner)),
        404,
        "Branch nothing not found");
  }

  @Test
  void permissions() {
    Token reader = bootstrap.loggedInUser("reader");

    assertGitHubError(
        api().put(repo + "/contents/a.md", json("message", "m", "content", base64("a"))),
        401,
        "Requires authentication");
    assertGitHubError(
        api()
            .put(
                repo + "/contents/a.md",
                json("message", "m", "content", base64("a")),
                bearer(reader)),
        403,
        "Must have push access to Repository.");
    assertThat(api().get(repo + "/contents/README.md").status()).isEqualTo(200);
  }

  /** Changes through the Contents API and pushes over git are the same commits. */
  @Test
  void theSameRepositoryOverGit() throws Exception {
    put("api.md", "From the API\n", "Add api.md");
    String pat = bootstrap.tokenFor(login, "repo");
    String url = baseUrl() + "/" + login + "/example-repo.git";
    try (LocalGit clone = LocalGit.cloneFrom(url, token(pat))) {
      assertThat(clone.directory().resolve("api.md")).hasContent("From the API");
      clone.commit("git.md", "From git\n", "Add git.md");
      clone.push(url, token(pat), "refs/heads/main:refs/heads/main");
    }

    JsonNode file = api().get(repo + "/contents/git.md", owner).json();
    assertThat(decode(file.get("content").asString())).isEqualTo("From git\n");
  }

  private void commitTree(List<Map<String, String>> entries) {
    String main =
        api().get(repo + "/branches/main", owner).json().get("commit").get("sha").asString();
    String base =
        api().get(repo + "/git/commits/" + main, owner).json().get("tree").get("sha").asString();
    Api.Response tree =
        api().post(repo + "/git/trees", json("base_tree", base, "tree", entries), bearer(owner));
    assertThat(tree.status()).as(tree.body()).isEqualTo(201);
    String commit =
        api()
            .post(
                repo + "/git/commits",
                json(
                    "message",
                    "Fixtures",
                    "tree",
                    tree.json().get("sha").asString(),
                    "parents",
                    List.of(main)),
                bearer(owner))
            .json()
            .get("sha")
            .asString();
    api().patch(repo + "/git/refs/heads/main", json("sha", commit), bearer(owner));
  }

  private String sha(String path) {
    return api().get(repo + "/contents/" + path, owner).json().get("sha").asString();
  }

  private Api.Response put(String path, String content, String message) {
    return api()
        .put(
            repo + "/contents/" + path,
            json("message", message, "content", base64(content)),
            bearer(owner));
  }

  private Api.Response put(String path, String content, String message, String sha) {
    return api()
        .put(
            repo + "/contents/" + path,
            json("message", message, "content", base64(content), "sha", sha),
            bearer(owner));
  }

  private Api.Response delete(String path, String body) {
    return api().send("DELETE", repo + "/contents/" + path, body, bearer(owner));
  }

  private static String base64(String content) {
    return Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8));
  }

  private static String decode(String content) {
    return new String(Base64.getMimeDecoder().decode(content), StandardCharsets.UTF_8);
  }
}
