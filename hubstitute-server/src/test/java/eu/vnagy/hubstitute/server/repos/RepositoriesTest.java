package eu.vnagy.hubstitute.server.repos;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubErrorWithoutStatus;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Logins;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GitHub;
import tools.jackson.databind.JsonNode;

/**
 * Repositories of users (DESIGN.md §5, §6): {@code POST /user/repos}, {@code GET}/{@code
 * PATCH}/{@code DELETE /repos/{owner}/{repo}}. Organisations' repositories are in {@link
 * OrganizationRepositoriesTest}.
 */
class RepositoriesTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token owner;
  private String login;

  @BeforeEach
  void setUp() {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    login = bootstrap.login(owner);
  }

  private Api.Response create(String body) {
    return api().post("/user/repos", body, bearer(owner));
  }

  private String path(String name) {
    return "/repos/" + login + "/" + name;
  }

  @Test
  void aRealClientCreatesAndReadsARepository() throws IOException {
    GitHub github = github(owner.serialize());

    GHRepository created =
        github.createRepository("example-repo").description("An example").private_(true).create();
    GHRepository read = github.getRepository(login + "/example-repo");

    assertThat(created.getId()).isEqualTo(read.getId());
    assertThat(read.getFullName()).isEqualTo(login + "/example-repo");
    assertThat(read.getDescription()).isEqualTo("An example");
    assertThat(read.isPrivate()).isTrue();
    assertThat(read.getOwnerName()).isEqualTo(login);
    assertThat(read.getDefaultBranch()).isEqualTo("main");
    assertThat(read.getHttpTransportUrl()).isEqualTo(baseUrl() + "/" + login + "/example-repo.git");
    assertThat(read.hasAdminAccess()).isTrue();
    assertThat(read.hasPushAccess()).isTrue();
  }

  @Test
  void theRepresentation() {
    Api.Response response =
        create(json("name", "example-repo", "homepage", "https://example.com", "has_wiki", false));

    assertThat(response.status()).isEqualTo(201);
    assertThat(response.header("Location")).isEqualTo(baseUrl() + path("example-repo"));
    JsonNode repo = response.json();
    assertThat(repo.get("name").asString()).isEqualTo("example-repo");
    assertThat(repo.get("owner").get("login").asString()).isEqualTo(login);
    assertThat(repo.get("private").asBoolean()).isFalse();
    assertThat(repo.get("visibility").asString()).isEqualTo("public");
    assertThat(repo.get("homepage").asString()).isEqualTo("https://example.com");
    assertThat(repo.get("description").isNull()).isTrue();
    assertThat(repo.get("has_wiki").asBoolean()).isFalse();
    assertThat(repo.get("has_issues").asBoolean()).isTrue();
    assertThat(repo.get("html_url").asString())
        .isEqualTo(baseUrl() + "/" + login + "/example-repo");
    assertThat(repo.get("clone_url").asString())
        .isEqualTo(baseUrl() + "/" + login + "/example-repo.git");
    assertThat(repo.get("ssh_url").asString())
        .isEqualTo("git@localhost:" + login + "/example-repo.git");
    assertThat(repo.get("branches_url").asString())
        .isEqualTo(baseUrl() + path("example-repo") + "/branches{/branch}");
    assertThat(repo.get("pushed_at").asString()).isEqualTo(repo.get("created_at").asString());
    assertThat(repo.path("organization").isObject()).isFalse();
    assertThat(repo.get("permissions").get("admin").asBoolean()).isTrue();
  }

  /** {@code auto_init}: GitHub's first commit, a README by the creator. */
  @Test
  void autoInitCommitsAReadme() throws IOException {
    create(json("name", "example-repo", "description", "Says hello", "auto_init", true));

    GHRepository repo = github(owner.serialize()).getRepository(login + "/example-repo");

    assertThat(repo.getBranches()).containsOnlyKeys("main");
    JsonNode branch = api().get(path("example-repo") + "/branches/main", owner).json();
    JsonNode commit = branch.get("commit");
    assertThat(commit.get("commit").get("message").asString()).isEqualTo("Initial commit");
    assertThat(commit.get("commit").get("author").get("name").asString()).isEqualTo(login);
    assertThat(commit.get("parents")).isEmpty();
  }

  /** The commit's author has the creator's name and email, so it's linked to them. */
  @Test
  void autoInitByAUserWithAProfile() {
    String alice = Logins.unique("alice");
    Token token =
        Token.forUser(alice).claim("name", "Alice Example").claim("email", alice + "@example.com");
    api().post("/user/repos", json("name", "example-repo", "auto_init", true), bearer(token));

    JsonNode commit =
        api().get("/repos/" + alice + "/example-repo/branches/main", token).json().get("commit");

    assertThat(commit.get("commit").get("author").get("name").asString())
        .isEqualTo("Alice Example");
    assertThat(commit.get("commit").get("author").get("email").asString())
        .isEqualTo(alice + "@example.com");
    assertThat(commit.get("author").get("login").asString()).isEqualTo(alice);
    assertThat(commit.get("committer").get("login").asString()).isEqualTo(alice);
  }

  @Test
  void createRequestSettings() {
    JsonNode repo =
        create(
                json(
                    "name",
                    "example-repo",
                    "has_discussions",
                    true,
                    "allow_merge_commit",
                    false,
                    "squash_merge_commit_title",
                    "PR_TITLE",
                    "squash_merge_commit_message",
                    "PR_BODY",
                    "merge_commit_title",
                    "PR_TITLE",
                    "merge_commit_message",
                    "PR_BODY"))
            .json();

    assertThat(repo.get("has_discussions").asBoolean()).isTrue();
    assertThat(repo.get("allow_merge_commit").asBoolean()).isFalse();
    assertThat(repo.get("squash_merge_commit_title").asString()).isEqualTo("PR_TITLE");
    assertThat(repo.get("squash_merge_commit_message").asString()).isEqualTo("PR_BODY");
    assertThat(repo.get("merge_commit_title").asString()).isEqualTo("PR_TITLE");
    assertThat(repo.get("merge_commit_message").asString()).isEqualTo("PR_BODY");
  }

  /** GitHub replaces what names can't contain with hyphens. */
  @Test
  void namesAreNormalised() {
    Api.Response response = create(json("name", "my example repo!"));

    assertThat(response.status()).isEqualTo(201);
    assertThat(response.json().get("name").asString()).isEqualTo("my-example-repo-");
  }

  /**
   * {@code .} and {@code ..} aren't names, and names longer than GitHub's 100 characters aren't
   * either. Names ending in {@code .git} are refused by hubstitute only, so that clone URLs, which
   * may leave out the {@code .git}, stay unambiguous.
   */
  @Test
  void invalidNames() {
    assertValidationFailed(create(json("name", ".")), "Repository", "name", "invalid");
    assertValidationFailed(create(json("name", "..")), "Repository", "name", "invalid");
    assertValidationFailed(create(json("name", "")), "Repository", "name", "invalid");
    assertValidationFailed(create(json("name", "x".repeat(101))), "Repository", "name", "invalid");
    assertValidationFailed(create(json("name", "example.git")), "Repository", "name", "invalid");
    assertValidationFailed(create(json("description", "x")), "Repository", "name", "missing_field");
  }

  /** Names are unique per owner, case-insensitively, with GitHub's message. */
  @Test
  void aTakenName() {
    create(json("name", "example-repo"));

    Api.Response response = create(json("name", "Example-Repo"));

    assertValidationFailed(response, "Repository", "name", "custom");
    assertThat(response.json().get("errors").get(0).get("message").asString())
        .isEqualTo("name already exists on this account");
  }

  /** hubstitute ships no templates and only SHA-1 repositories, so it says so. */
  @Test
  void unsupportedOptions() {
    assertValidationFailed(
        create(json("name", "a", "gitignore_template", "Java")),
        "Repository",
        "gitignore_template",
        "custom");
    assertValidationFailed(
        create(json("name", "b", "license_template", "mit")),
        "Repository",
        "license_template",
        "custom");
    assertValidationFailed(
        create(json("name", "c", "hash_algorithm", "sha256")),
        "Repository",
        "hash_algorithm",
        "custom");
    assertThat(create(json("name", "d", "hash_algorithm", "sha1")).status()).isEqualTo(201);
  }

  @Test
  void invalidSettings() {
    assertValidationFailed(
        create(json("name", "a", "description", "x".repeat(1025))),
        "Repository",
        "description",
        "invalid");
    assertValidationFailed(
        create(json("name", "b", "homepage", "not a url")), "Repository", "homepage", "invalid");
    assertValidationFailed(
        create(json("name", "c", "homepage", "https://example.com/" + "x".repeat(2048))),
        "Repository",
        "homepage",
        "invalid");
  }

  @Test
  void creatingNeedsAUser() {
    assertGitHubError(
        api().post("/user/repos", json("name", "example-repo")), 401, "Requires authentication");
  }

  @Test
  void namesAreCaseInsensitive() {
    create(json("name", "Example-Repo"));

    Api.Response response = api().get("/repos/" + login.toUpperCase() + "/example-repo", owner);

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.json().get("name").asString()).isEqualTo("Example-Repo");
  }

  /** Anyone may read a public repository; anonymous callers get no {@code permissions}. */
  @Test
  void publicRepositories() {
    create(json("name", "example-repo"));
    Token stranger = bootstrap.loggedInUser("stranger");

    JsonNode anonymous = api().get(path("example-repo")).json();
    JsonNode asStranger = api().get(path("example-repo"), stranger).json();

    assertThat(anonymous.has("permissions")).isFalse();
    assertThat(asStranger.get("permissions").get("pull").asBoolean()).isTrue();
    assertThat(asStranger.get("permissions").get("push").asBoolean()).isFalse();
    assertThat(asStranger.get("permissions").get("admin").asBoolean()).isFalse();
  }

  /** As on GitHub, a private repository doesn't exist for anyone without access. */
  @Test
  void privateRepositoriesAreHidden() {
    create(json("name", "example-repo", "private", true));
    Token stranger = bootstrap.loggedInUser("stranger");

    assertGitHubError(api().get(path("example-repo")), 404, "Not Found");
    assertGitHubError(api().get(path("example-repo"), stranger), 404, "Not Found");
    assertGitHubError(
        api().patch(path("example-repo"), json("description", "x"), bearer(stranger)),
        404,
        "Not Found");
    assertGitHubError(api().delete(path("example-repo"), bearer(stranger)), 404, "Not Found");
    assertThat(api().get(path("example-repo"), bootstrap.admin()).status()).isEqualTo(200);
  }

  @Test
  void unknownRepositories() {
    assertGitHubError(api().get(path("no-such-repo")), 404, "Not Found");
    assertGitHubError(api().get("/repos/no-such-owner/example-repo"), 404, "Not Found");
  }

  @Test
  void aRealClientUpdatesARepository() throws IOException {
    GitHub github = github(owner.serialize());
    GHRepository repo = github.createRepository("example-repo").create();

    repo.update().description("Updated").homepage("https://example.com").wiki(false).done();

    GHRepository read = github.getRepository(login + "/example-repo");
    assertThat(read.getDescription()).isEqualTo("Updated");
    assertThat(read.getHomepage()).isEqualTo("https://example.com");
    assertThat(read.hasWiki()).isFalse();
    assertThat(read.hasIssues()).isTrue();
  }

  /** Only what the body has changes. */
  @Test
  void updatingSettings() {
    create(json("name", "example-repo", "description", "Kept", "allow_rebase_merge", false));

    JsonNode repo =
        api()
            .patch(
                path("example-repo"),
                json(
                    "visibility",
                    "private",
                    "allow_auto_merge",
                    true,
                    "squash_merge_commit_title",
                    "PR_TITLE",
                    "merge_commit_message",
                    "BLANK",
                    "merge_commit_title",
                    "PR_TITLE",
                    "squash_merge_commit_message",
                    "BLANK",
                    "pull_request_creation_policy",
                    "collaborators_only",
                    "has_pull_requests",
                    false,
                    "allow_update_branch",
                    true,
                    "allow_forking",
                    false,
                    "web_commit_signoff_required",
                    true,
                    "security_and_analysis",
                    Map.of()),
                bearer(owner))
            .json();

    assertThat(repo.get("description").asString()).isEqualTo("Kept");
    assertThat(repo.get("allow_rebase_merge").asBoolean()).isFalse();
    assertThat(repo.get("private").asBoolean()).isTrue();
    assertThat(repo.get("allow_auto_merge").asBoolean()).isTrue();
    assertThat(repo.get("squash_merge_commit_title").asString()).isEqualTo("PR_TITLE");
    assertThat(repo.get("merge_commit_message").asString()).isEqualTo("BLANK");
    assertThat(repo.get("merge_commit_title").asString()).isEqualTo("PR_TITLE");
    assertThat(repo.get("squash_merge_commit_message").asString()).isEqualTo("BLANK");
    assertThat(repo.get("pull_request_creation_policy").asString()).isEqualTo("collaborators_only");
    assertThat(repo.get("has_pull_requests").asBoolean()).isFalse();
    assertThat(repo.get("allow_update_branch").asBoolean()).isTrue();
    assertThat(repo.get("allow_forking").asBoolean()).isFalse();
    assertThat(repo.get("web_commit_signoff_required").asBoolean()).isTrue();
  }

  /** {@code private} is the older way to say it; {@code visibility} wins when both are there. */
  @Test
  void privateAndVisibility() {
    create(json("name", "example-repo"));

    JsonNode repo =
        api()
            .patch(
                path("example-repo"), json("private", true, "visibility", "public"), bearer(owner))
            .json();
    JsonNode again = api().patch(path("example-repo"), json("private", true), bearer(owner)).json();

    assertThat(repo.get("visibility").asString()).isEqualTo("public");
    assertThat(again.get("visibility").asString()).isEqualTo("private");
  }

  /**
   * The deprecated {@code use_squash_pr_title_as_default}, as GitHub documents it: {@code
   * squash_merge_commit_title} {@code PR_TITLE}, or back to the default.
   */
  @Test
  void useSquashPrTitleAsDefault() {
    create(json("name", "example-repo"));

    JsonNode on =
        api()
            .patch(
                path("example-repo"), json("use_squash_pr_title_as_default", true), bearer(owner))
            .json();
    JsonNode off =
        api()
            .patch(
                path("example-repo"), json("use_squash_pr_title_as_default", false), bearer(owner))
            .json();

    assertThat(on.get("squash_merge_commit_title").asString()).isEqualTo("PR_TITLE");
    assertThat(off.get("squash_merge_commit_title").asString()).isEqualTo("COMMIT_OR_PR_TITLE");
  }

  @Test
  void clearingTheDescription() {
    create(json("name", "example-repo", "description", "Gone soon", "homepage", "https://x.org"));

    JsonNode repo =
        api()
            .patch(path("example-repo"), "{\"description\":null,\"homepage\":null}", bearer(owner))
            .json();

    assertThat(repo.get("description").isNull()).isTrue();
    assertThat(repo.get("homepage").isNull()).isTrue();
  }

  /** Renaming: the old name is gone. GitHub would redirect it; hubstitute doesn't (yet). */
  @Test
  void renaming() {
    create(json("name", "example-repo"));
    create(json("name", "taken"));

    Api.Response renamed =
        api().patch(path("example-repo"), json("name", "new name"), bearer(owner));

    assertThat(renamed.json().get("name").asString()).isEqualTo("new-name");
    assertThat(api().get(path("new-name"), owner).status()).isEqualTo(200);
    assertThat(api().get(path("example-repo"), owner).status()).isEqualTo(404);
    assertValidationFailed(
        api().patch(path("new-name"), json("name", "Taken"), bearer(owner)),
        "Repository",
        "name",
        "custom");
  }

  /** An archived repository is read-only until it's unarchived. */
  @Test
  void archiving() {
    create(json("name", "example-repo"));

    Api.Response archived =
        api().patch(path("example-repo"), json("archived", true), bearer(owner));
    Api.Response change =
        api().patch(path("example-repo"), json("description", "x"), bearer(owner));
    Api.Response unarchived =
        api().patch(path("example-repo"), json("archived", false), bearer(owner));

    assertThat(archived.json().get("archived").asBoolean()).isTrue();
    assertGitHubError(change, 403, "Repository was archived so is read-only.");
    assertThat(unarchived.json().get("archived").asBoolean()).isFalse();
  }

  /** The default branch must exist; it's {@code HEAD} in git. */
  @Test
  void theDefaultBranchMustExist() {
    create(json("name", "example-repo"));

    assertValidationFailed(
        api().patch(path("example-repo"), json("default_branch", "develop"), bearer(owner)),
        "Repository",
        "default_branch",
        "invalid");
  }

  @Test
  void invalidUpdates() {
    create(json("name", "example-repo"));

    assertValidationFailed(
        api().patch(path("example-repo"), json("has_wiki", "no"), bearer(owner)),
        "Repository",
        "has_wiki",
        "invalid");
    assertValidationFailed(
        api().patch(path("example-repo"), json("name", 42), bearer(owner)),
        "Repository",
        "name",
        "invalid");
    assertValidationFailed(
        api().patch(path("example-repo"), json("visibility", "internal"), bearer(owner)),
        "Repository",
        "visibility",
        "invalid");
    assertValidationFailed(
        api().patch(path("example-repo"), json("homepage", "not a url"), bearer(owner)),
        "Repository",
        "homepage",
        "invalid");
    assertGitHubError(
        api().patch(path("example-repo"), "[]", bearer(owner)), 400, "Problems parsing JSON");
  }

  /** A {@code PATCH} without a body changes nothing. */
  @Test
  void anEmptyUpdate() {
    create(json("name", "example-repo"));

    Api.Response response = api().patch(path("example-repo"), null, bearer(owner));

    assertThat(response.status()).isEqualTo(200);
    assertThat(response.json().get("name").asString()).isEqualTo("example-repo");
  }

  @Test
  void onlyAdminsUpdateAndDelete() {
    create(json("name", "example-repo"));
    Token stranger = bootstrap.loggedInUser("stranger");

    assertGitHubError(
        api().patch(path("example-repo"), json("description", "x"), bearer(stranger)),
        403,
        "Must have admin rights to Repository.");
    assertGitHubErrorWithoutStatus(
        api().delete(path("example-repo"), bearer(stranger)),
        403,
        "Must have admin rights to Repository.");
    assertGitHubError(
        api().patch(path("example-repo"), json("description", "x")),
        401,
        "Requires authentication");
  }

  /** The row goes, then the bare repository (DESIGN.md §6). */
  @Test
  void aRealClientDeletesARepository() throws IOException {
    GitHub github = github(owner.serialize());
    GHRepository repo = github.createRepository("example-repo").create();
    Path directory = repositoriesDirectory().resolve(repo.getId() + ".git");
    assertThat(directory).isDirectory();

    repo.delete();

    assertThatThrownBy(() -> github.getRepository(login + "/example-repo"))
        .isInstanceOf(FileNotFoundException.class);
    assertThat(directory).doesNotExist();
    assertThat(create(json("name", "example-repo")).status()).isEqualTo(201);
  }

  @Test
  void usersCountTheirRepositories() {
    create(json("name", "public-one"));
    create(json("name", "private-one", "private", true));
    create(json("name", "private-two", "private", true));

    JsonNode own = api().get("/user", owner).json();
    JsonNode others = api().get("/users/" + login).json();

    assertThat(own.get("public_repos").asInt()).isEqualTo(1);
    assertThat(own.get("owned_private_repos").asInt()).isEqualTo(2);
    assertThat(own.get("total_private_repos").asInt()).isEqualTo(2);
    assertThat(others.get("public_repos").asInt()).isEqualTo(1);
    assertThat(others.has("owned_private_repos")).isFalse();
  }

  /**
   * Consistency (DESIGN.md §6): when git can't create the bare repository, the request fails and
   * leaves no row behind. The failure is real: the repositories directory is made a file.
   */
  @Test
  void aGitFailureLeavesNoRepository() throws IOException {
    Path repositories = repositoriesDirectory();
    Path moved = repositories.resolveSibling("repositories-moved");
    Files.move(repositories, moved);
    Files.writeString(repositories, "not a directory");
    Api.Response response;
    try {
      response = create(json("name", "example-repo"));
    } finally {
      Files.delete(repositories);
      Files.move(moved, repositories);
    }

    assertGitHubError(response, 500, "Server Error");
    assertGitHubError(api().get(path("example-repo"), owner), 404, "Not Found");
    assertThat(create(json("name", "example-repo")).status()).isEqualTo(201);
  }
}
