package eu.vnagy.hubstitute.server.gitdata;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubErrorWithoutStatus;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static eu.vnagy.hubstitute.server.testsupport.LocalGit.token;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The Git Data API's refs. Error messages are GitHub's where its documentation or clients show them
 * ({@code Reference already exists}, {@code Update is not a fast forward}, {@code Git Repository is
 * empty.}); {@code Reference does not exist} and {@code Object does not exist} are ours.
 */
class RefsTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token owner;
  private String login;
  private String repo;
  private String main;

  @BeforeEach
  void setUp() {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    login = bootstrap.login(owner);
    api().post("/user/repos", json("name", "example-repo", "auto_init", true), bearer(owner));
    repo = "/repos/" + login + "/example-repo";
    main = api().get(repo + "/branches/main", owner).json().get("commit").get("sha").asString();
  }

  @Test
  void getARef() {
    JsonNode ref = api().get(repo + "/git/ref/heads/main", owner).json();

    assertThat(ref.get("ref").asString()).isEqualTo("refs/heads/main");
    assertThat(ref.get("url").asString()).isEqualTo(baseUrl() + repo + "/git/refs/heads/main");
    assertThat(ref.get("node_id").asString()).isNotEmpty();
    assertThat(ref.get("object").get("type").asString()).isEqualTo("commit");
    assertThat(ref.get("object").get("sha").asString()).isEqualTo(main);
    assertThat(ref.get("object").get("url").asString())
        .isEqualTo(baseUrl() + repo + "/git/commits/" + main);
    assertGitHubError(api().get(repo + "/git/ref/heads/nothing", owner), 404, "Not Found");
    assertGitHubError(api().get(repo + "/git/ref/heads", owner), 404, "Not Found");
  }

  @Test
  void createRefs() {
    Api.Response created = post(json("ref", "refs/heads/feature/a", "sha", main));

    assertThat(created.status()).isEqualTo(201);
    assertThat(created.header("Location"))
        .isEqualTo(baseUrl() + repo + "/git/refs/heads/feature/a");
    assertThat(created.json().get("ref").asString()).isEqualTo("refs/heads/feature/a");
    assertThat(api().get(repo + "/branches/feature/a", owner).status()).isEqualTo(200);
    assertGitHubErrorWithoutStatus(
        post(json("ref", "refs/heads/feature/a", "sha", main)), 422, "Reference already exists");
  }

  /** GitHub's rule: {@code refs/…} with at least two slashes, and a valid git ref name. */
  @Test
  void invalidRefNames() {
    for (String name : List.of("heads/main", "refs/main", "refs/heads/a..b", "refs/heads/a b")) {
      assertGitHubErrorWithoutStatus(
          post(json("ref", name, "sha", main)), 422, "Reference name is not valid: " + name);
    }
  }

  @Test
  void invalidCreateRefRequests() {
    assertValidationFailed(post(json("sha", main)), "Reference", "ref", "missing_field");
    assertValidationFailed(post(json("ref", "refs/heads/a")), "Reference", "sha", "missing_field");
    assertGitHubErrorWithoutStatus(
        post(json("ref", "refs/heads/a", "sha", "0".repeat(40))), 422, "Object does not exist");
    assertGitHubErrorWithoutStatus(
        post(json("ref", "refs/heads/a", "sha", "main")), 422, "Object does not exist");
  }

  /** GitHub's documentation: no refs in an empty repository (one without branches). */
  @Test
  void emptyRepositories() {
    api().post("/user/repos", json("name", "empty-repo"), bearer(owner));
    String empty = "/repos/" + login + "/empty-repo";
    String blob =
        api()
            .post(empty + "/git/blobs", json("content", "x"), bearer(owner))
            .json()
            .get("sha")
            .asString();

    assertGitHubError(
        api().post(empty + "/git/refs", json("ref", "refs/heads/main", "sha", blob), bearer(owner)),
        409,
        "Git Repository is empty.");
    assertGitHubError(
        api().get(empty + "/git/ref/heads/main", owner), 409, "Git Repository is empty.");
    assertGitHubError(
        api().get(empty + "/git/matching-refs/heads", owner), 409, "Git Repository is empty.");
    assertGitHubError(
        api().patch(empty + "/git/refs/heads/main", json("sha", blob), bearer(owner)),
        409,
        "Git Repository is empty.");
    assertGitHubError(
        api().delete(empty + "/git/refs/heads/main", bearer(owner)),
        409,
        "Git Repository is empty.");
  }

  @Test
  void matchingRefs() throws Exception {
    for (String name : List.of("feature-b", "feature-a", "fix")) {
      post(json("ref", "refs/heads/" + name, "sha", main));
    }
    post(json("ref", "refs/tags/v1", "sha", main));

    assertThat(names(api().get(repo + "/git/matching-refs/heads/feat", owner)))
        .containsExactly("refs/heads/feature-a", "refs/heads/feature-b");
    assertThat(names(api().get(repo + "/git/matching-refs/tags", owner)))
        .containsExactly("refs/tags/v1");
    assertThat(names(api().get(repo + "/git/matching-refs/", owner)))
        .containsExactly(
            "refs/heads/feature-a",
            "refs/heads/feature-b",
            "refs/heads/fix",
            "refs/heads/main",
            "refs/tags/v1");
    assertThat(api().get(repo + "/git/matching-refs/heads/nothing", owner).json()).isEmpty();
  }

  /** An annotated tag's ref points at the tag object. */
  @Test
  void annotatedTags() throws Exception {
    String pat = bootstrap.tokenFor(login, "repo");
    try (LocalGit clone =
        LocalGit.cloneFrom(baseUrl() + "/" + login + "/example-repo.git", token(pat))) {
      clone.annotatedTag("v1.0");
      clone.push(
          baseUrl() + "/" + login + "/example-repo.git", token(pat), "refs/tags/*:refs/tags/*");
    }

    JsonNode tag = api().get(repo + "/git/ref/tags/v1.0", owner).json();

    assertThat(tag.get("object").get("type").asString()).isEqualTo("tag");
    assertThat(tag.get("object").get("sha").asString()).isNotEqualTo(main);
    assertThat(tag.get("object").get("url").asString()).contains("/git/tags/");
  }

  @Test
  void updateRefs() {
    String next = commit(main);
    Api.Response updated =
        api().patch(repo + "/git/refs/heads/main", json("sha", next), bearer(owner));

    assertThat(updated.status()).isEqualTo(200);
    assertThat(updated.json().get("object").get("sha").asString()).isEqualTo(next);
    String sibling = commit(main);
    assertGitHubErrorWithoutStatus(
        api().patch(repo + "/git/refs/heads/main", json("sha", sibling), bearer(owner)),
        422,
        "Update is not a fast forward");
    assertThat(
            api()
                .patch(
                    repo + "/git/refs/heads/main",
                    json("sha", sibling, "force", true),
                    bearer(owner))
                .json()
                .get("object")
                .get("sha")
                .asString())
        .isEqualTo(sibling);
    assertThat(
            api()
                .patch(
                    repo + "/git/refs/heads/main",
                    json("sha", sibling, "force", false),
                    bearer(owner))
                .status())
        .isEqualTo(200);
  }

  /** A ref that doesn't point at a commit can only be moved by force. */
  @Test
  void nonCommitRefs() {
    String blob =
        api()
            .post(repo + "/git/blobs", json("content", "x"), bearer(owner))
            .json()
            .get("sha")
            .asString();
    post(json("ref", "refs/blobs/x", "sha", blob));
    assertThat(
            api().get(repo + "/git/ref/blobs/x", owner).json().get("object").get("type").asString())
        .isEqualTo("blob");

    assertGitHubErrorWithoutStatus(
        api().patch(repo + "/git/refs/blobs/x", json("sha", main), bearer(owner)),
        422,
        "Update is not a fast forward");
  }

  @Test
  void invalidUpdateRefRequests() {
    assertValidationFailed(
        api().patch(repo + "/git/refs/heads/main", json("force", true), bearer(owner)),
        "Reference",
        "sha",
        "missing_field");
    assertGitHubErrorWithoutStatus(
        api().patch(repo + "/git/refs/heads/nothing", json("sha", main), bearer(owner)),
        422,
        "Reference does not exist");
    assertGitHubErrorWithoutStatus(
        api().patch(repo + "/git/refs/heads/main", json("sha", "0".repeat(40)), bearer(owner)),
        422,
        "Object does not exist");
  }

  @Test
  void deleteRefs() {
    post(json("ref", "refs/heads/feature", "sha", main));

    assertThat(api().delete(repo + "/git/refs/heads/feature", bearer(owner)).status())
        .isEqualTo(204);
    assertGitHubError(api().get(repo + "/git/ref/heads/feature", owner), 404, "Not Found");
    // The description's 422 for a ref that doesn't exist has no body.
    Api.Response again = api().delete(repo + "/git/refs/heads/feature", bearer(owner));
    assertThat(again.status()).isEqualTo(422);
    assertThat(again.body()).isEmpty();
  }

  @Test
  void writingNeedsPushAccess() {
    Token reader = bootstrap.loggedInUser("reader");

    assertGitHubError(
        api().post(repo + "/git/refs", json("ref", "refs/heads/x", "sha", main), bearer(reader)),
        403,
        "Must have push access to Repository.");
    assertGitHubError(
        api().patch(repo + "/git/refs/heads/main", json("sha", main), bearer(reader)),
        403,
        "Must have push access to Repository.");
    assertGitHubError(
        api().delete(repo + "/git/refs/heads/main", bearer(reader)),
        403,
        "Must have push access to Repository.");
    assertThat(api().get(repo + "/git/ref/heads/main", reader).status()).isEqualTo(200);
  }

  /**
   * The older {@code GET …/git/refs[/{ref}]}, which GitHub still serves and older clients use: the
   * ref itself if it exists, else the refs starting with it.
   */
  @Test
  void legacyRefPaths() {
    post(json("ref", "refs/heads/feature", "sha", main));

    assertThat(api().get(repo + "/git/refs/heads/main", owner).json().get("ref").asString())
        .isEqualTo("refs/heads/main");
    assertThat(names(api().get(repo + "/git/refs/heads", owner)))
        .containsExactly("refs/heads/feature", "refs/heads/main");
    assertThat(names(api().get(repo + "/git/refs", owner)))
        .containsExactly("refs/heads/feature", "refs/heads/main");
    assertGitHubError(api().get(repo + "/git/refs/heads/nothing", owner), 404, "Not Found");
  }

  private String commit(String parent) {
    String tree =
        api().get(repo + "/git/commits/" + parent, owner).json().get("tree").get("sha").asString();
    return api()
        .post(
            repo + "/git/commits",
            json(
                "message", "Commit " + System.nanoTime(), "tree", tree, "parents", List.of(parent)),
            bearer(owner))
        .json()
        .get("sha")
        .asString();
  }

  private Api.Response post(String body) {
    return api().post(repo + "/git/refs", body, bearer(owner));
  }

  private static List<String> names(Api.Response response) {
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json().valueStream().map(ref -> ref.get("ref").asString()).toList();
  }
}
