package eu.vnagy.hubstitute.server.gitdata;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubErrorWithoutStatus;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectInserter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The Git Data API's blobs and trees. */
class BlobsAndTreesTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token owner;
  private String login;
  private String repo;

  @BeforeEach
  void setUp() {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    login = bootstrap.login(owner);
    api().post("/user/repos", json("name", "example-repo", "auto_init", true), bearer(owner));
    repo = "/repos/" + login + "/example-repo";
  }

  @Test
  void createAndGetATextBlob() {
    Api.Response created = post("/git/blobs", json("content", "Hello\n"));

    String sha = blobSha("Hello\n".getBytes(StandardCharsets.UTF_8));
    assertThat(created.status()).isEqualTo(201);
    assertThat(created.json().get("sha").asString()).isEqualTo(sha);
    assertThat(created.json().get("url").asString())
        .isEqualTo(baseUrl() + repo + "/git/blobs/" + sha);
    assertThat(created.header("Location")).isEqualTo(created.json().get("url").asString());

    JsonNode blob = api().get(repo + "/git/blobs/" + sha, owner).json();
    assertThat(blob.get("content").asString()).isEqualTo("SGVsbG8K\n");
    assertThat(blob.get("encoding").asString()).isEqualTo("base64");
    assertThat(blob.get("size").asInt()).isEqualTo(6);
    assertThat(blob.get("node_id").asString()).isNotEmpty();
  }

  /** Base64 in, Base64 out, 60 characters a line (GitHub's documented examples). */
  @Test
  void binaryBlobs() {
    byte[] content = new byte[100];
    for (int i = 0; i < content.length; i++) {
      content[i] = (byte) i;
    }
    String encoded = Base64.getEncoder().encodeToString(content);
    String sha =
        post("/git/blobs", json("content", encoded, "encoding", "base64"))
            .json()
            .get("sha")
            .asString();

    String read = api().get(repo + "/git/blobs/" + sha, owner).json().get("content").asString();
    assertThat(sha).isEqualTo(blobSha(content));
    assertThat(read.split("\n"))
        .hasSize(3)
        .allSatisfy(line -> assertThat(line).hasSizeLessThanOrEqualTo(60));
    assertThat(Base64.getMimeDecoder().decode(read)).isEqualTo(content);
  }

  @Test
  void emptyBlobs() {
    String sha = post("/git/blobs", json("content", "")).json().get("sha").asString();

    assertThat(api().get(repo + "/git/blobs/" + sha, owner).json().get("content").asString())
        .isEmpty();
  }

  @Test
  void invalidBlobs() {
    assertValidationFailed(
        post("/git/blobs", json("encoding", "base64")), "Blob", "content", "missing_field");
    assertValidationFailed(
        post("/git/blobs", json("content", "x", "encoding", "latin1")),
        "Blob",
        "encoding",
        "invalid");
    assertValidationFailed(
        post("/git/blobs", json("content", "not base64!", "encoding", "base64")),
        "Blob",
        "content",
        "invalid");
  }

  /** {@code utf-8} is the default; {@code utf8} is accepted too. */
  @Test
  void textEncodings() {
    assertThat(post("/git/blobs", "{\"content\": \"x\", \"encoding\": null}").status())
        .isEqualTo(201);
    assertThat(post("/git/blobs", json("content", "x", "encoding", "utf8")).status())
        .isEqualTo(201);
    assertThat(post("/git/blobs", json("content", "x", "encoding", "utf-8")).status())
        .isEqualTo(201);
  }

  /** Not a blob, or not there: {@code 404}. */
  @Test
  void unknownBlobs() {
    String tree = tree("main").get("sha").asString();

    assertGitHubError(api().get(repo + "/git/blobs/" + tree, owner), 404, "Not Found");
    assertGitHubError(api().get(repo + "/git/blobs/" + "0".repeat(40), owner), 404, "Not Found");
    assertGitHubError(api().get(repo + "/git/blobs/not-a-sha", owner), 404, "Not Found");
  }

  /** Objects are only added, so they can be created in an empty repository too. */
  @Test
  void blobsInAnEmptyRepository() {
    api().post("/user/repos", json("name", "empty-repo"), bearer(owner));

    Api.Response created =
        api()
            .post("/repos/" + login + "/empty-repo/git/blobs", json("content", "x"), bearer(owner));

    assertThat(created.status()).isEqualTo(201);
  }

  @Test
  void writingNeedsPushAccess() {
    Token reader = bootstrap.loggedInUser("reader");
    api().post("/user/repos", json("name", "private-repo", "private", true), bearer(owner));

    assertGitHubError(
        api().post(repo + "/git/blobs", json("content", "x"), bearer(reader)),
        403,
        "Must have push access to Repository.");
    assertGitHubError(
        api().post(repo + "/git/blobs", json("content", "x")), 401, "Requires authentication");
    assertGitHubError(
        api()
            .post(
                "/repos/" + login + "/private-repo/git/blobs",
                json("content", "x"),
                bearer(reader)),
        404,
        "Not Found");
    api().patch(repo, json("archived", true), bearer(owner));
    assertGitHubError(
        post("/git/blobs", json("content", "x")), 403, "Repository was archived so is read-only.");
  }

  @Test
  void treesWithNestedPaths() {
    Api.Response created =
        post(
            "/git/trees",
            json(
                "tree",
                List.of(
                    entry("README.md", "100644", "content", "# Readme\n"),
                    entry("docs/guide/intro.md", "100644", "content", "Intro\n"),
                    entry("docs/index.md", "100644", "content", "Index\n"))));

    assertThat(created.status()).isEqualTo(201);
    JsonNode tree = created.json();
    assertThat(created.header("Location")).isEqualTo(tree.get("url").asString());
    assertThat(tree.get("truncated").asBoolean()).isFalse();
    assertThat(
            tree.get("tree")
                .valueStream()
                .map(e -> e.get("path").asString() + " " + e.get("type").asString()))
        .containsExactly("README.md blob", "docs tree");
    JsonNode readme = tree.get("tree").get(0);
    assertThat(readme.get("mode").asString()).isEqualTo("100644");
    assertThat(readme.get("size").asInt()).isEqualTo(9);
    assertThat(readme.get("url").asString()).endsWith("/git/blobs/" + readme.get("sha").asString());
    assertThat(tree.get("tree").get(1).get("mode").asString()).isEqualTo("040000");
    assertThat(tree.get("tree").get(1).has("size")).isFalse();

    JsonNode recursive =
        api().get(repo + "/git/trees/" + tree.get("sha").asString() + "?recursive=1", owner).json();
    assertThat(recursive.get("tree").valueStream().map(e -> e.get("path").asString()))
        .containsExactly("README.md", "docs", "docs/guide", "docs/guide/intro.md", "docs/index.md");
  }

  /**
   * On top of a base tree: entries replace those at the same path, {@code "sha": null} deletes a
   * path, a tree entry replaces a whole directory.
   */
  @Test
  void treesOnABaseTree() {
    String docs =
        post("/git/trees", json("tree", List.of(entry("a.md", "100644", "content", "A\n"))))
            .json()
            .get("sha")
            .asString();
    String base =
        post(
                "/git/trees",
                json(
                    "tree",
                    List.of(
                        entry("keep.txt", "100644", "content", "keep\n"),
                        entry("gone.txt", "100644", "content", "gone\n"),
                        entry("dir/old.txt", "100644", "content", "old\n"),
                        entry("docs/b.md", "100644", "content", "B\n"))))
            .json()
            .get("sha")
            .asString();
    String blob = post("/git/blobs", json("content", "#!/bin/sh\n")).json().get("sha").asString();
    Map<String, Object> delete = new HashMap<>();
    delete.put("path", "gone.txt");
    delete.put("mode", "100644");
    delete.put("sha", null);
    Map<String, Object> deleteDirectory = new HashMap<>(delete);
    deleteDirectory.put("path", "dir");
    deleteDirectory.put("mode", "040000");

    JsonNode tree =
        post(
                "/git/trees",
                json(
                    "base_tree",
                    base,
                    "tree",
                    List.of(
                        delete,
                        deleteDirectory,
                        entry("docs", "040000", "sha", docs),
                        entry("run.sh", "100755", "sha", blob),
                        entry("link", "120000", "content", "keep.txt"),
                        entry("lib", "160000", "sha", "a".repeat(40)))))
            .json();

    JsonNode recursive =
        api().get(repo + "/git/trees/" + tree.get("sha").asString() + "?recursive", owner).json();
    assertThat(recursive.get("tree").valueStream())
        .extracting(
            e -> e.get("path").asString(),
            e -> e.get("mode").asString(),
            e -> e.get("type").asString())
        .containsExactly(
            tuple("docs", "040000", "tree"),
            tuple("docs/a.md", "100644", "blob"),
            tuple("keep.txt", "100644", "blob"),
            tuple("lib", "160000", "commit"),
            tuple("link", "120000", "blob"),
            tuple("run.sh", "100755", "blob"));
    assertThat(recursive.get("tree").get(3).has("url")).isFalse();
  }

  /** {@code "base_tree": null} is no base tree. */
  @Test
  void nullBaseTrees() {
    Api.Response created =
        post(
            "/git/trees",
            "{\"base_tree\": null, \"tree\": [{\"path\": \"a\", \"mode\": \"100644\", \"content\": \"a\"}]}");

    assertThat(created.status()).isEqualTo(201);
    assertThat(created.json().get("tree")).hasSize(1);
  }

  /** GitHub's documentation: deleting a file that doesn't exist is an error. */
  @Test
  void deletingWhatIsNotThere() {
    Map<String, Object> delete = new HashMap<>();
    delete.put("path", "nothing.txt");
    delete.put("mode", "100644");
    delete.put("sha", null);

    Api.Response response = post("/git/trees", json("tree", List.of(delete)));

    assertGitHubErrorWithoutStatus(
        response, 422, "tree.path nothing.txt doesn't exist, so it can't be deleted");
  }

  @Test
  void invalidTrees() {
    String tree = tree("main").get("sha").asString();
    assertValidationFailed(
        post("/git/trees", json("base_tree", tree)), "Tree", "tree", "missing_field");
    assertValidationFailed(post("/git/trees", json("tree", "x")), "Tree", "tree", "invalid");
    assertValidationFailed(
        post("/git/trees", json("tree", List.of(Map.of("mode", "100644", "content", "x")))),
        "Tree",
        "tree.path",
        "missing_field");
    assertValidationFailed(
        post("/git/trees", json("tree", List.of(Map.of("path", "a", "content", "x")))),
        "Tree",
        "tree.mode",
        "missing_field");
    assertValidationFailed(
        post("/git/trees", json("tree", List.of(entry("a", "100600", "content", "x")))),
        "Tree",
        "tree.mode",
        "invalid");
    assertValidationFailed(
        post(
            "/git/trees",
            json(
                "tree",
                List.of(Map.of("path", "a", "mode", "100644", "type", "tree", "content", "x")))),
        "Tree",
        "tree.type",
        "invalid");
    assertValidationFailed(
        post("/git/trees", json("tree", List.of(entry("../a", "100644", "content", "x")))),
        "Tree",
        "tree.path",
        "invalid");
    assertValidationFailed(
        post("/git/trees", json("tree", List.of(entry("", "100644", "content", "x")))),
        "Tree",
        "tree.path",
        "invalid");
    assertValidationFailed(
        post("/git/trees", json("tree", List.of(Map.of("path", "a", "mode", "100644")))),
        "Tree",
        "tree.sha",
        "missing_field");
    assertValidationFailed(
        post("/git/trees", json("tree", List.of(entry("a", "040000", "content", "x")))),
        "Tree",
        "tree.content",
        "invalid");
    assertValidationFailed(
        post("/git/trees", json("tree", List.of(entry("a", "160000", "sha", "main")))),
        "Tree",
        "tree.sha",
        "invalid");
    assertValidationFailed(
        post(
            "/git/trees",
            json("tree", List.of(Map.of("path", 7, "mode", "100644", "content", "x")))),
        "Tree",
        "tree.path",
        "invalid");
    assertValidationFailed(
        post("/git/trees", json("base_tree", 7, "tree", List.of())),
        "Tree",
        "base_tree",
        "invalid");
    assertValidationFailed(
        post("/git/trees", json("base_tree", "0".repeat(40), "tree", List.of())),
        "Tree",
        "base_tree",
        "invalid");
    assertGitHubErrorWithoutStatus(
        post(
            "/git/trees",
            json(
                "tree",
                List.of(Map.of("path", "a", "mode", "100644", "sha", tree, "content", "x")))),
        422,
        "Must supply either tree.sha or content, not both");
    assertGitHubErrorWithoutStatus(
        post("/git/trees", json("tree", List.of(entry("a", "100644", "sha", tree)))),
        422,
        "tree.sha " + tree + " is not a valid blob");
    assertGitHubErrorWithoutStatus(
        post("/git/trees", json("tree", List.of(entry("a", "040000", "sha", "0".repeat(40))))),
        422,
        "tree.sha " + "0".repeat(40) + " is not a valid tree");
  }

  /** A tree by SHA, or the tree of a commit, branch or tag. */
  @Test
  void gettingTrees() {
    JsonNode byBranch = tree("main");
    String commit =
        api().get(repo + "/branches/main", owner).json().get("commit").get("sha").asString();

    assertThat(byBranch.get("tree").valueStream().map(e -> e.get("path").asString()))
        .containsExactly("README.md");
    assertThat(tree(commit).get("sha")).isEqualTo(byBranch.get("sha"));
    assertThat(tree(byBranch.get("sha").asString()).get("sha")).isEqualTo(byBranch.get("sha"));
    assertGitHubError(api().get(repo + "/git/trees/nothing", owner), 404, "Not Found");
    for (String invalid : List.of("a..b", "main%5E%7Bbogus%7D", "main@%7B", "main:README.md")) {
      assertGitHubError(api().get(repo + "/git/trees/" + invalid, owner), 404, "Not Found");
    }
  }

  /** Reading needs read access only: anyone may read a public repository's objects. */
  @Test
  void anonymousReads() {
    String tree = tree("main").get("sha").asString();

    assertThat(api().get(repo + "/git/trees/" + tree).status()).isEqualTo(200);
  }

  private JsonNode tree(String treeish) {
    Api.Response response = api().get(repo + "/git/trees/" + treeish, owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json();
  }

  private Api.Response post(String path, String body) {
    return api().post(repo + path, body, bearer(owner));
  }

  private static Map<String, Object> entry(String path, String mode, String field, String value) {
    return Map.of("path", path, "mode", mode, field, value);
  }

  static String blobSha(byte[] content) {
    try (ObjectInserter.Formatter formatter = new ObjectInserter.Formatter()) {
      return formatter.idFor(Constants.OBJ_BLOB, content).name();
    }
  }
}
