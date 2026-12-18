package eu.vnagy.hubstitute.server.repos;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubErrorWithoutStatus;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.io.IOException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHRepository;
import tools.jackson.databind.JsonNode;

/**
 * Organisations' repositories ({@code POST /orgs/{org}/repos}) and who may do what with them
 * (DESIGN.md §5): owners have admin rights, members write access.
 */
class OrganizationRepositoriesTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token owner;
  private Token member;
  private Token stranger;
  private String org;

  @BeforeEach
  void setUp() {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    member = bootstrap.loggedInUser("member");
    stranger = bootstrap.loggedInUser("stranger");
    org = bootstrap.organization("octo-org", bootstrap.login(owner));
    bootstrap.addMember(org, bootstrap.login(member), "member");
  }

  private Api.Response create(Token token, String body) {
    return api().post("/orgs/" + org + "/repos", body, bearer(token));
  }

  private String path(String name) {
    return "/repos/" + org + "/" + name;
  }

  @Test
  void aRealClientCreatesAnOrganisationRepository() throws IOException {
    GHRepository repo =
        github(member.serialize()).getOrganization(org).createRepository("example-repo").create();

    assertThat(repo.getFullName()).isEqualTo(org + "/example-repo");
    assertThat(repo.getOwnerName()).isEqualTo(org);
    JsonNode read = api().get(path("example-repo"), member).json();
    assertThat(read.get("owner").get("type").asString()).isEqualTo("Organization");
    assertThat(read.get("organization").get("login").asString()).isEqualTo(org);
  }

  /** {@code visibility} wins over the older {@code private}. */
  @Test
  void visibility() {
    JsonNode byVisibility =
        create(owner, json("name", "a", "visibility", "private", "private", false)).json();
    JsonNode byPrivate = create(owner, json("name", "b", "private", true)).json();
    JsonNode byDefault = create(owner, json("name", "c")).json();
    JsonNode publicByVisibility =
        create(owner, json("name", "d", "visibility", "public", "private", true)).json();

    assertThat(byVisibility.get("visibility").asString()).isEqualTo("private");
    assertThat(byPrivate.get("visibility").asString()).isEqualTo("private");
    assertThat(byDefault.get("visibility").asString()).isEqualTo("public");
    assertThat(publicByVisibility.get("visibility").asString()).isEqualTo("public");
  }

  @Test
  void createRequestSettings() {
    JsonNode repo =
        create(
                owner,
                json(
                    "name",
                    "example-repo",
                    "has_issues",
                    false,
                    "is_template",
                    true,
                    "use_squash_pr_title_as_default",
                    true,
                    "squash_merge_commit_message",
                    "PR_BODY",
                    "merge_commit_title",
                    "PR_TITLE",
                    "merge_commit_message",
                    "BLANK",
                    "hash_algorithm",
                    "sha1",
                    "team_id",
                    42))
            .json();

    assertThat(repo.get("has_issues").asBoolean()).isFalse();
    assertThat(repo.get("is_template").asBoolean()).isTrue();
    assertThat(repo.get("squash_merge_commit_title").asString()).isEqualTo("PR_TITLE");
    assertThat(repo.get("squash_merge_commit_message").asString()).isEqualTo("PR_BODY");
    assertThat(repo.get("merge_commit_title").asString()).isEqualTo("PR_TITLE");
    assertThat(repo.get("merge_commit_message").asString()).isEqualTo("BLANK");
  }

  /** {@code squash_merge_commit_title} wins over the deprecated {@code use_squash_pr_title…}. */
  @Test
  void squashMergeCommitTitleWins() {
    JsonNode repo =
        create(
                owner,
                json(
                    "name",
                    "example-repo",
                    "use_squash_pr_title_as_default",
                    true,
                    "squash_merge_commit_title",
                    "COMMIT_OR_PR_TITLE"))
            .json();

    assertThat(repo.get("squash_merge_commit_title").asString()).isEqualTo("COMMIT_OR_PR_TITLE");
  }

  /**
   * Only members create repositories (GitHub's default for members). GitHub's message for outsiders
   * isn't documented; this is the one it shows where members may not create them.
   */
  @Test
  void outsidersDontCreateRepositories() {
    assertGitHubError(
        create(stranger, json("name", "example-repo")),
        403,
        "You need admin access to the organization before adding a repository to it.");
    assertGitHubError(
        api().post("/orgs/" + org + "/repos", json("name", "example-repo")),
        401,
        "Requires authentication");
    assertGitHubError(
        api().post("/orgs/no-such-org/repos", json("name", "example-repo"), bearer(owner)),
        404,
        "Not Found");
    assertThat(create(bootstrap.admin(), json("name", "by-site-admin")).status()).isEqualTo(201);
  }

  @Test
  void permissions() {
    create(owner, json("name", "example-repo", "private", true));

    JsonNode asOwner = api().get(path("example-repo"), owner).json().get("permissions");
    JsonNode asMember = api().get(path("example-repo"), member).json().get("permissions");

    assertThat(asOwner.get("admin").asBoolean()).isTrue();
    assertThat(asMember.get("admin").asBoolean()).isFalse();
    assertThat(asMember.get("push").asBoolean()).isTrue();
    assertThat(asMember.get("pull").asBoolean()).isTrue();
    assertGitHubError(api().get(path("example-repo"), stranger), 404, "Not Found");
  }

  /** Members have write access, not admin rights. */
  @Test
  void membersDontUpdateOrDelete() {
    create(member, json("name", "example-repo"));

    assertGitHubError(
        api().patch(path("example-repo"), json("description", "x"), bearer(member)),
        403,
        "Must have admin rights to Repository.");
    assertGitHubErrorWithoutStatus(
        api().delete(path("example-repo"), bearer(member)),
        403,
        "Must have admin rights to Repository.");
    assertThat(api().delete(path("example-repo"), bearer(owner)).status()).isEqualTo(204);
  }

  /** Owners see the private repositories counted; others only the public ones. */
  @Test
  void organisationsCountTheirRepositories() {
    create(owner, json("name", "public-one"));
    create(owner, json("name", "private-one", "private", true));

    JsonNode asOwner = api().get("/orgs/" + org, owner).json();
    JsonNode asStranger = api().get("/orgs/" + org, stranger).json();

    assertThat(asOwner.get("public_repos").asInt()).isEqualTo(1);
    assertThat(asOwner.get("owned_private_repos").asInt()).isEqualTo(1);
    assertThat(asOwner.get("total_private_repos").asInt()).isEqualTo(1);
    assertThat(asStranger.get("public_repos").asInt()).isEqualTo(1);
    assertThat(asStranger.path("owned_private_repos").isNumber()).isFalse();
  }
}
