package eu.vnagy.hubstitute.server.ui;

import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import eu.vnagy.hubstitute.server.testsupport.Api;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class IssuesUiTest extends UiTest {

  @Test
  void aUserOpensCommentsOnClosesAndReopensAnIssue() {
    KeycloakUsers.User alice = KeycloakUsers.create("alice", false);
    String repo = "/repos/" + alice.username() + "/example-repo";
    assertThat(
            api()
                .post("/user/repos", json("name", "example-repo", "auto_init", true), bearer(alice))
                .status())
        .isEqualTo(201);
    logIn(alice, repo.substring(1) + "/issues");
    expect(page.getByText("No open issues.")).isVisible();

    link("New issue").click();
    field("Title").fill("Found a bug");
    field("Description").fill("Steps to reproduce:\n1. Look\n");
    button("Create issue").click();
    expect(heading("Found a bug #1")).isVisible();

    field("Comment").fill("Me too");
    button("Comment").click();
    expect(page.getByRole(AriaRole.REGION, new Page.GetByRoleOptions().setName("Comments")))
        .containsText("Me too");

    button("Close issue").click();
    expect(button("Reopen issue")).isVisible();
    JsonNode issue = api().get(repo + "/issues/1", bearer(alice)).json();
    assertThat(issue.get("state").asString()).isEqualTo("closed");
    assertThat(issue.get("comments").asInt()).isEqualTo(1);
    assertThat(issue.get("body").asString()).isEqualTo("Steps to reproduce:\n1. Look\n");

    link("Issues").click();
    expect(page.getByText("No open issues.")).isVisible();
    button("Closed").click();
    expect(issues()).containsText("Found a bug");

    issues().getByRole(AriaRole.LINK).first().click();
    button("Reopen issue").click();
    expect(button("Close issue")).isVisible();

    // What others do through the API shows up too.
    Api.Response other = api().post(repo + "/issues", json("title", "Another one"), bearer(alice));
    assertThat(other.status()).isEqualTo(201);
    link("Issues").click();
    expect(issues()).containsText("Another one");
    expect(issues()).containsText("Found a bug");
  }

  /**
   * Bodies and comments are GitHub Flavored Markdown: headings, links (bare URLs too), lists. Raw
   * HTML stays text, and links to anything but http(s) and mailto go nowhere.
   */
  @Test
  void bodiesAndCommentsAreMarkdown() {
    KeycloakUsers.User alice = KeycloakUsers.create("alice", false);
    String repo = "/repos/" + alice.username() + "/example-repo";
    api().post("/user/repos", json("name", "example-repo", "auto_init", true), bearer(alice));
    api()
        .post(
            repo + "/issues",
            json(
                "title",
                "Markdown",
                "body",
                "## Results\n\nSee [the docs](https://docs.example.test/guide).\n"
                    + "<b>raw</b> and [a trap](javascript:alert(1))"),
            bearer(alice));
    api()
        .post(
            repo + "/issues/1/comments",
            json("body", "- Pull Request: http://git.example.test/octo-org/example-repo/pull/3"),
            bearer(alice));

    logIn(alice, repo.substring(1) + "/issues/1");

    expect(page.getByRole(AriaRole.HEADING, new Page.GetByRoleOptions().setName("Results")))
        .isVisible();
    expect(link("the docs")).hasAttribute("href", "https://docs.example.test/guide");
    expect(link("http://git.example.test/octo-org/example-repo/pull/3"))
        .hasAttribute("href", "http://git.example.test/octo-org/example-repo/pull/3");
    expect(page.getByText("<b>raw</b>", new Page.GetByTextOptions().setExact(false))).isVisible();
    assertThat(page.locator("a[href^='javascript']").count()).isZero();
  }

  /**
   * Links to hubstitute (its external URL) and to github.com, for a repository hubstitute has, open
   * the UI's pages; their text stays as written. Everything else keeps its link: github.com links
   * to what hubstitute doesn't have, paths the UI has no page for, and other hosts.
   */
  @Test
  void linksToHubstituteAndGithubComOpenTheUisPages() {
    KeycloakUsers.User alice = KeycloakUsers.create("alice", false);
    String login = alice.username();
    String repo = "/repos/" + login + "/example-repo";
    api().post("/user/repos", json("name", "example-repo", "auto_init", true), bearer(alice));
    String external = UiEnvironment.uiOrigin();
    String ui = "/_hubstitute/ui";
    api()
        .post(
            repo + "/issues",
            json(
                "title",
                "Links",
                "body",
                "| What | Where |\n|---|---|\n"
                    + "| pull request | "
                    + external
                    + "/"
                    + login
                    + "/example-repo/pull/3 |\n"
                    + "| run | [the run]("
                    + external
                    + "/"
                    + login
                    + "/example-repo/actions/runs/29) |\n"
                    + "| API | [an issue]("
                    + external
                    + repo
                    + "/issues/1) |\n"),
            bearer(alice));
    api()
        .post(
            repo + "/issues/1/comments",
            json(
                "body",
                "Run started: https://github.com/"
                    + login
                    + "/example-repo/actions/runs/29/job/31\n"
                    + "[the file](https://github.com/"
                    + login
                    + "/example-repo/blob/main/README.md#L2)\n"
                    + "[elsewhere](https://github.com/octo-org/not-here/pull/1)\n"
                    + "[a commit]("
                    + external
                    + "/"
                    + login
                    + "/example-repo/commit/abc123)\n"
                    + "[another host](https://git.example.test/"
                    + login
                    + "/example-repo/pull/3)\n"
                    + "`https://github.com/"
                    + login
                    + "/example-repo`"),
            bearer(alice));

    logIn(alice, repo.substring(1) + "/issues/1");

    String pull = external + "/" + login + "/example-repo/pull/3";
    expect(link(pull)).hasAttribute("href", ui + repo + "/pulls/3");
    expect(link(pull)).hasAttribute("title", pull);
    expect(link("the run")).hasAttribute("href", ui + repo + "/actions/runs/29");
    expect(link("an issue")).hasAttribute("href", ui + repo + "/issues/1");
    expect(link("https://github.com/" + login + "/example-repo/actions/runs/29/job/31"))
        .hasAttribute("href", ui + repo + "/actions/runs/29");
    expect(link("the file")).hasAttribute("href", ui + repo + "/code/main/README.md");
    expect(link("elsewhere")).hasAttribute("href", "https://github.com/octo-org/not-here/pull/1");
    expect(link("a commit"))
        .hasAttribute("href", external + "/" + login + "/example-repo/commit/abc123");
    expect(link("another host"))
        .hasAttribute("href", "https://git.example.test/" + login + "/example-repo/pull/3");
    assertThat(page.locator("code a").count()).isZero();

    link("the file").click();
    expect(page).hasURL(java.util.regex.Pattern.compile(".*" + repo + "/code/main/README.md$"));
  }

  private com.microsoft.playwright.Locator issues() {
    return page.getByRole(AriaRole.LIST, new Page.GetByRoleOptions().setName("Issues"));
  }
}
