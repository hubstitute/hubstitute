package eu.vnagy.hubstitute.server.ui;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.LocalGit.token;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.actions.ActionsTestSupport;
import eu.vnagy.hubstitute.server.testsupport.Api;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * GitHub's web URLs, which the API's {@code html_url}s are: each redirects to the web UI's page for
 * the same thing, so that a link someone opens shows a page, as on github.com. Where the UI has no
 * page, they stay {@code 404}. They never stand in the way of the API or of git.
 */
class WebPagesTest extends ActionsTestSupport {

  private static final String UI = "/_hubstitute/ui";
  private static final String JOBS = "jobs:\n  noop:\n    runs-on: ubuntu-latest\n    steps: []\n";

  @Test
  void theHtmlUrlsOfARepositoryAndWhatIsInItOpenTheUisPages() throws Exception {
    String page = UI + "/repos/" + login + "/example-repo";
    assertOpens(get(repo).get("html_url"), page);

    commit("main", ".github/workflows/issues.yml", "name: Issues\non: issues\n" + JOBS);
    JsonNode issue = created(api().post(repo + "/issues", json("title", "A bug"), bearer(owner)));
    assertOpens(issue.get("html_url"), page + "/issues/" + issue.get("number").asInt());

    // A branch whose name has a slash, and a file whose name needs encoding.
    local.checkoutNewBranch("feature/x");
    commit("feature/x", "docs/read me.md", "# Read me\n");
    JsonNode pull =
        created(
            api()
                .post(
                    repo + "/pulls",
                    json("title", "A feature", "head", "feature/x", "base", "main"),
                    bearer(owner)));
    assertOpens(pull.get("html_url"), page + "/pulls/" + pull.get("number").asInt());
    assertOpens(pull.get("_links").get("html").get("href"), page + "/pulls/2");

    JsonNode run = get(actions + "/runs").get("workflow_runs").get(0);
    String runPage = page + "/actions/runs/" + run.get("id").asLong();
    assertOpens(run.get("html_url"), runPage);
    // Runs have jobs only with an executor: ActRunsTest opens a job's html_url.

    // GitHub's paths don't say where a ref ends: the longest branch or tag wins.
    assertOpens(
        get(repo + "/contents/docs/read%20me.md?ref=feature/x").get("html_url"),
        page + "/code/feature%2Fx/docs/read%20me.md");
    assertOpens(
        get(repo + "/branches/feature/x").get("_links").get("html"), page + "/code/feature%2Fx/");
    JsonNode workflow = get(actions + "/workflows").get("workflows").get(0);
    assertOpens(workflow.get("html_url"), page + "/code/main/.github/workflows/issues.yml");
  }

  @Test
  void anOrganisationsHtmlUrlOpensItsPageAUsersHasNone() {
    String org = bootstrap.organization("web-org", login);
    assertOpens(get("/orgs/" + org).get("html_url"), UI + "/orgs/" + org);
    assertOpens("/" + org.toUpperCase(), UI + "/orgs/" + org);

    // The UI has no page of a user.
    String userPage = get("/users/" + login).get("html_url").asString();
    assertThat(api().get(path(userPage)).status()).isEqualTo(404);
    assertThat(api().get("/nobody-" + login).status()).isEqualTo(404);
  }

  @Test
  void gitHubsOtherPagesOfARepositoryOpenTheUisToo() throws Exception {
    String web = "/" + login + "/example-repo";
    String page = UI + "/repos/" + login + "/example-repo";
    assertOpens(web + ".git", page);
    assertOpens(web + "/issues", page + "/issues");
    assertOpens(web + "/issues/new", page + "/issues/new");
    assertOpens(web + "/pulls", page + "/pulls");
    assertOpens(web + "/pull/7/files", page + "/pulls/7");
    assertOpens(web + "/actions", page + "/actions");
    assertOpens(web + "/actions/runs/12/job/34", page + "/actions/runs/12");
    // A SHA, or a ref hubstitute doesn't have: the first segment is the ref.
    assertOpens(web + "/tree/0123abc/src/main", page + "/code/0123abc/src/main");
    assertOpens(web + "/blob/main", page + "/code/main/");

    // A tag with a slash in its name.
    local.commit("README.md", "# Example\n", "Add README.md");
    local.git().tag().setName("v1/rc").setAnnotated(false).call();
    local.push(url, token(pat), "refs/tags/v1/rc:refs/tags/v1/rc");
    assertOpens(web + "/blob/v1/rc/README.md", page + "/code/v1%2Frc/README.md");
  }

  @Test
  void refsOfAPrivateRepositoryAreLookedUpOnlyForWhoCanReadIt() throws Exception {
    commit("main", "README.md", "# Example\n");
    local.checkoutNewBranch("feature/x");
    commit("feature/x", "CHANGELOG.md", "# Changes\n");
    assertThat(api().patch(repo, json("private", true), bearer(owner)).status()).isEqualTo(200);
    String tree = "/" + login + "/example-repo/tree/feature/x/CHANGELOG.md";
    String code = UI + "/repos/" + login + "/example-repo/code/";

    assertOpens(api().get(tree, owner), code + "feature%2Fx/CHANGELOG.md");
    // Anyone else learns nothing about the repository's branches.
    assertOpens(api().get(tree), code + "feature/x/CHANGELOG.md");
  }

  @Test
  void pagesTheUiHasNoneOfAreNotFound() throws Exception {
    commit("main", "README.md", "# Example\n");
    String web = "/" + login + "/example-repo";
    JsonNode commit = get(repo + "/commits/main");
    for (String path :
        new String[] {
          path(commit.get("html_url").asString()),
          web + "/compare/main...main",
          web + "/releases/tag/v1",
          web + "/issues/abc",
          web + "/issues/0",
          web + "/pull/1.diff",
          web + "/actions/runs/x",
          web + "/tree/",
          web + "/wiki",
        }) {
      assertThat(api().get(path).status()).as(path).isEqualTo(404);
    }
    // Only GET: anything else is an unknown path.
    assertThat(api().post(web + "/issues", json("title", "x"), bearer(owner)).status())
        .isEqualTo(404);
  }

  /**
   * No path under one of GitHub's API namespaces is a web page, though some look like one ({@code
   * /orgs/{org}/issues}): unknown API paths stay {@code 404} for API clients, and the API's
   * endpoints answer as before.
   */
  @Test
  void theApiAndGitAreNotShadowed() throws Exception {
    for (String namespace : apiNamespaces()) {
      for (String path :
          new String[] {
            "/" + namespace,
            "/" + namespace + "/x",
            "/" + namespace + "/x/issues",
            "/" + namespace + "/x/issues/1",
            "/" + namespace + "/x/pulls",
            "/" + namespace + "/x/pull/1",
            "/" + namespace + "/x/actions",
            "/" + namespace + "/x/actions/runs/1",
            "/" + namespace + "/x/tree/main/README.md",
          }) {
        Api.Response response = api().get(path);
        assertThat(String.valueOf(response.header("Location"))).as(path).doesNotContain(UI);
      }
    }
    assertThat(api().get(repo).status()).isEqualTo(200);
    assertThat(api().get("/users/" + login).status()).isEqualTo(200);
    assertThat(api().get("/orgs/" + login + "/issues").status()).isEqualTo(404);
    assertThat(api().get("/repos/" + login + "/issues").status()).isEqualTo(404);

    // git's smart HTTP, with or without .git.
    commit("main", "README.md", "# Example\n");
    for (String git : new String[] {".git", ""}) {
      Api.Response refs =
          api().get("/" + login + "/example-repo" + git + "/info/refs?service=git-upload-pack");
      assertThat(refs.status()).isEqualTo(200);
      assertThat(refs.header("Content-Type"))
          .isEqualTo("application/x-git-upload-pack-advertisement");
    }

    // hubstitute's own paths.
    assertThat(api().get(UI).header("Location")).endsWith(UI + "/");
    assertThat(api().get(UI + "/issues").status()).isEqualTo(200);
    assertThat(api().get("/_hubstitute/health").status()).isEqualTo(200);
    assertThat(api().get("/_x").status()).isEqualTo(404);
    assertThat(api().get("/_x/y/issues").status()).isEqualTo(404);
  }

  /** The first segments of every path in the vendored GitHub API descriptions. */
  private static Set<String> apiNamespaces() throws Exception {
    Set<String> namespaces = new TreeSet<>();
    JsonMapper mapper = JsonMapper.builder().build();
    try (var files = Files.list(Path.of(System.getProperty("hubstitute.github-descriptions")))) {
      for (Path file : files.filter(f -> f.toString().endsWith(".json")).toList()) {
        mapper
            .readTree(file.toFile())
            .get("paths")
            .propertyNames()
            .forEach(p -> namespaces.add(p.substring(1).split("/")[0]));
      }
    }
    namespaces.remove("");
    assertThat(namespaces).contains("repos", "orgs", "users", "admin", "search");
    return namespaces;
  }

  private JsonNode get(String path) {
    Api.Response response = api().get(path, owner);
    assertThat(response.status()).as(path + ": " + response.body()).isEqualTo(200);
    return response.json();
  }

  private static JsonNode created(Api.Response response) {
    assertThat(response.status()).as(response.body()).isEqualTo(201);
    return response.json();
  }

  /** The path of one of hubstitute's URLs. */
  private String path(String url) {
    assertThat(url).startsWith(baseUrl() + "/");
    return url.substring(baseUrl().length());
  }

  /** Requesting the URL, anonymously as from a browser, redirects to the UI's page. */
  private void assertOpens(JsonNode htmlUrl, String uiPage) {
    assertOpens(path(htmlUrl.asString()), uiPage);
  }

  private void assertOpens(String path, String uiPage) {
    assertOpens(api().get(path), uiPage);
  }

  private void assertOpens(Api.Response response, String uiPage) {
    assertThat(response.status()).as(response.body()).isEqualTo(302);
    assertThat(response.header("Location")).isEqualTo(baseUrl() + uiPage);
  }
}
