package eu.vnagy.hubstitute.server.gitdata;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubErrorWithoutStatus;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Logins;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The Git Data API's commits. */
class CommitsTest extends IntegrationTest {

  private static final String SIGNATURE =
      "-----BEGIN PGP SIGNATURE-----\n\niQEzBAABCAAdFiEE\n-----END PGP SIGNATURE-----";

  private Token owner;
  private String login;
  private String repo;
  private String tree;
  private String parent;

  @BeforeEach
  void setUp() {
    Bootstrap bootstrap = new Bootstrap(api());
    login = Logins.unique("alice");
    owner = Token.forUser(login).claim("name", "Alice Example");
    bootstrap.login(owner);
    api().post("/user/repos", json("name", "example-repo", "auto_init", true), bearer(owner));
    repo = "/repos/" + login + "/example-repo";
    JsonNode main = api().get(repo + "/branches/main", owner).json().get("commit");
    parent = main.get("sha").asString();
    tree = main.get("commit").get("tree").get("sha").asString();
  }

  @Test
  void createAndGetACommit() {
    Api.Response created =
        post(
            json(
                "message",
                "Second commit",
                "tree",
                tree,
                "parents",
                List.of(parent),
                "author",
                Map.of(
                    "name", "Bob", "email", "bob@example.com", "date", "2026-01-02T05:04:05+02:00"),
                "committer",
                Map.of("name", "Carol", "email", "carol@example.com")));

    assertThat(created.status()).as(created.body()).isEqualTo(201);
    JsonNode commit = created.json();
    String sha = commit.get("sha").asString();
    assertThat(created.header("Location")).isEqualTo(baseUrl() + repo + "/git/commits/" + sha);
    assertThat(commit.get("url").asString()).isEqualTo(created.header("Location"));
    assertThat(commit.get("html_url").asString())
        .isEqualTo(baseUrl() + "/" + login + "/example-repo/commit/" + sha);
    assertThat(commit.get("message").asString()).isEqualTo("Second commit");
    assertThat(commit.get("author").get("name").asString()).isEqualTo("Bob");
    assertThat(commit.get("author").get("date").asString()).isEqualTo("2026-01-02T03:04:05Z");
    assertThat(commit.get("committer").get("name").asString()).isEqualTo("Carol");
    assertThat(commit.get("tree").get("sha").asString()).isEqualTo(tree);
    assertThat(commit.get("parents").get(0).get("sha").asString()).isEqualTo(parent);
    assertThat(commit.get("parents").get(0).get("html_url").asString())
        .endsWith("/commit/" + parent);
    assertThat(commit.get("verification").get("verified").asBoolean()).isFalse();
    assertThat(commit.get("verification").get("reason").asString()).isEqualTo("unsigned");

    assertThat(api().get(repo + "/git/commits/" + sha, owner).json()).isEqualTo(commit);
  }

  /** The author is the caller unless given, the committer the author; dates are now. */
  @Test
  void defaultAuthorAndCommitter() {
    Instant before = Instant.now().minusSeconds(1);

    JsonNode commit = post(json("message", "Root commit", "tree", tree)).json();

    assertThat(commit.get("parents")).isEmpty();
    assertThat(commit.get("author").get("name").asString()).isEqualTo("Alice Example");
    assertThat(commit.get("author").get("email").asString())
        .isEqualTo(login + "@users.noreply.localhost");
    assertThat(Instant.parse(commit.get("author").get("date").asString())).isAfter(before);
    assertThat(commit.get("committer")).isEqualTo(commit.get("author"));
  }

  /** A signature is stored as the commit's {@code gpgsig}; hubstitute doesn't verify it. */
  @Test
  void signedCommits() {
    JsonNode commit =
        post(json(
                "message",
                "Signed",
                "tree",
                tree,
                "parents",
                List.of(parent),
                "signature",
                SIGNATURE))
            .json();

    assertThat(commit.get("verification").get("reason").asString()).isEqualTo("unknown_key");
    assertThat(commit.get("verification").get("signature").asString()).isEqualTo(SIGNATURE);
    JsonNode viaBranch =
        api().get(repo + "/git/commits/" + commit.get("sha").asString(), owner).json();
    assertThat(viaBranch.get("verification")).isEqualTo(commit.get("verification"));
  }

  @Test
  void invalidCommits() {
    assertValidationFailed(post(json("tree", tree)), "Commit", "message", "missing_field");
    assertValidationFailed(post(json("message", "m")), "Commit", "tree", "missing_field");
    assertValidationFailed(
        post(json("message", "m", "tree", tree, "author", Map.of("email", "a@example.com"))),
        "Commit",
        "author.name",
        "missing_field");
    assertValidationFailed(
        post(json("message", "m", "tree", tree, "author", Map.of("name", "A"))),
        "Commit",
        "author.email",
        "missing_field");
    assertValidationFailed(
        post(json("message", "m", "tree", tree, "committer", Map.of("email", "c@example.com"))),
        "Commit",
        "committer.name",
        "missing_field");
    assertValidationFailed(
        post(json("message", "m", "tree", tree, "committer", Map.of("name", "C"))),
        "Commit",
        "committer.email",
        "missing_field");
    assertValidationFailed(
        post(
            json(
                "message",
                "m",
                "tree",
                tree,
                "author",
                Map.of("name", "A", "email", "a@example.com", "date", "yesterday"))),
        null,
        "date",
        "invalid");
    assertGitHubErrorWithoutStatus(
        post(json("message", "m", "tree", parent)), 422, "Tree SHA does not exist");
    assertGitHubErrorWithoutStatus(
        post("{\"message\": \"m\", \"tree\": \"" + tree + "\", \"parents\": [null]}"),
        422,
        "Parent SHA does not exist or is not a commit object");
    assertGitHubErrorWithoutStatus(
        post(json("message", "m", "tree", tree, "parents", List.of(tree))),
        422,
        "Parent SHA does not exist or is not a commit object");
  }

  @Test
  void unknownCommits() {
    assertGitHubError(api().get(repo + "/git/commits/" + tree, owner), 404, "Not Found");
    assertGitHubError(api().get(repo + "/git/commits/main", owner), 404, "Not Found");
  }

  private Api.Response post(String body) {
    return api().post(repo + "/git/commits", body, bearer(owner));
  }
}
