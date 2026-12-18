package eu.vnagy.hubstitute.server.repos;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.LocalGit.token;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * {@code GET /repos/{owner}/{repo}/branches}, {@code …/branches/{branch}} and {@code …/tags}: read
 * from git, paginated as GitHub paginates (DESIGN.md §4).
 */
class BranchesAndTagsTest extends IntegrationTest {

  private Token owner;
  private String repo;
  private String sha;

  @BeforeEach
  void setUp() throws Exception {
    Bootstrap bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    String login = bootstrap.login(owner);
    Api.Response created = api().post("/user/repos", json("name", "example-repo"), bearer(owner));
    repo = "/repos/" + login + "/example-repo";
    try (LocalGit local = LocalGit.init()) {
      sha = local.commit("README.md", "# example-repo\n", "First commit");
      for (String tag : List.of("v1", "v2", "v3")) {
        local.lightweightTag(tag);
      }
      local.push(
          created.json().get("clone_url").asString(),
          token(bootstrap.tokenFor(login)),
          "refs/heads/main:refs/heads/main",
          "refs/heads/main:refs/heads/b-one",
          "refs/heads/main:refs/heads/c-two",
          "refs/tags/*:refs/tags/*");
    }
  }

  /** Branches come sorted by name. */
  @Test
  void theShortBranchRepresentation() {
    JsonNode branches = api().get(repo + "/branches", owner).json();

    assertThat(branches)
        .extracting(b -> b.get("name").asString())
        .containsExactly("b-one", "c-two", "main");
    JsonNode main = branches.get(2);
    assertThat(main.get("commit").get("sha").asString()).isEqualTo(sha);
    assertThat(main.get("commit").get("url").asString())
        .isEqualTo(baseUrl() + repo + "/commits/" + sha);
    assertThat(main.get("protected").asBoolean()).isFalse();
  }

  /** hubstitute has no branch protection: no branch is protected. */
  @Test
  void onlyProtectedBranches() {
    assertThat(api().get(repo + "/branches?protected=true", owner).json()).isEmpty();
    assertThat(api().get(repo + "/branches?protected=false", owner).json()).hasSize(3);
  }

  @Test
  void theBranchRepresentation() {
    JsonNode branch = api().get(repo + "/branches/main", owner).json();

    assertThat(branch.get("name").asString()).isEqualTo("main");
    assertThat(branch.get("protected").asBoolean()).isFalse();
    assertThat(branch.get("protection").get("enabled").asBoolean()).isFalse();
    assertThat(branch.get("protection_url").asString())
        .isEqualTo(baseUrl() + repo + "/branches/main/protection");
    assertThat(branch.get("_links").get("self").asString())
        .isEqualTo(baseUrl() + repo + "/branches/main");
    JsonNode commit = branch.get("commit");
    assertThat(commit.get("sha").asString()).isEqualTo(sha);
    assertThat(commit.get("commit").get("message").asString()).isEqualTo("First commit");
    assertThat(commit.get("commit").get("tree").get("url").asString())
        .startsWith(baseUrl() + repo + "/git/trees/");
    assertThat(commit.get("commit").get("verification").get("verified").asBoolean()).isFalse();
    assertThat(commit.get("author").isNull()).isTrue();
  }

  @Test
  void unknownBranches() {
    assertGitHubError(api().get(repo + "/branches/no-such-branch", owner), 404, "Branch not found");
  }

  /** Tags come sorted by name; the order GitHub uses isn't documented. */
  @Test
  void theTagRepresentation() {
    JsonNode tags = api().get(repo + "/tags", owner).json();

    assertThat(tags).extracting(t -> t.get("name").asString()).containsExactly("v1", "v2", "v3");
    JsonNode tag = tags.get(0);
    assertThat(tag.get("commit").get("sha").asString()).isEqualTo(sha);
    assertThat(tag.get("zipball_url").asString())
        .isEqualTo(baseUrl() + repo + "/zipball/refs/tags/v1");
    assertThat(tag.get("tarball_url").asString())
        .isEqualTo(baseUrl() + repo + "/tarball/refs/tags/v1");
  }

  /**
   * GitHub's {@code Link} header, with {@code first}/{@code prev} once past the first page. The
   * links keep the request's other parameters; {@code page} goes last.
   */
  @Test
  void pagination() {
    Api.Response first = api().get(repo + "/branches?per_page=1", owner);
    Api.Response second = api().get(repo + "/branches?per_page=1&page=2", owner);
    Api.Response last = api().get(repo + "/branches?page=3&per_page=1", owner);
    Api.Response beyond = api().get(repo + "/branches?per_page=1&page=9", owner);

    String url = baseUrl() + repo + "/branches?per_page=1&page=";
    assertThat(first.json()).extracting(b -> b.get("name").asString()).containsExactly("b-one");
    assertThat(first.header("Link"))
        .isEqualTo("<" + url + "2>; rel=\"next\", <" + url + "3>; rel=\"last\"");
    assertThat(second.json()).extracting(b -> b.get("name").asString()).containsExactly("c-two");
    assertThat(second.header("Link"))
        .isEqualTo(
            "<"
                + url
                + "1>; rel=\"prev\", <"
                + url
                + "3>; rel=\"next\", <"
                + url
                + "3>; rel=\"last\", <"
                + url
                + "1>; rel=\"first\"");
    assertThat(last.header("Link"))
        .isEqualTo("<" + url + "2>; rel=\"prev\", <" + url + "1>; rel=\"first\"");
    assertThat(beyond.json()).isEmpty();
    assertThat(api().get(repo + "/branches", owner).header("Link")).isNull();
  }

  /** {@code per_page} is at most 100; values that aren't positive numbers are ignored. */
  @Test
  void pageSizes() {
    List<String> sizes = new ArrayList<>();
    for (String perPage : List.of("1000", "0", "lots")) {
      sizes.add(perPage + ":" + api().get(repo + "/tags?per_page=" + perPage, owner).json().size());
    }

    assertThat(sizes).containsExactly("1000:3", "0:3", "lots:3");
    assertThat(api().get(repo + "/tags?page=-1", owner).json()).hasSize(3);
  }

  @Test
  void anEmptyRepositoryHasNoBranches() {
    Api.Response created = api().post("/user/repos", json("name", "empty"), bearer(owner));
    String empty = created.json().get("url").asString().substring(baseUrl().length());

    assertThat(api().get(empty + "/branches", owner).json()).isEmpty();
    assertThat(api().get(empty + "/tags", owner).json()).isEmpty();
  }

  @Test
  void privateRepositoriesHideTheirBranches() {
    api().patch(repo, json("private", true), bearer(owner));

    assertGitHubError(api().get(repo + "/branches"), 404, "Not Found");
    assertGitHubError(api().get(repo + "/branches/main"), 404, "Not Found");
    assertGitHubError(api().get(repo + "/tags"), 404, "Not Found");
  }
}
