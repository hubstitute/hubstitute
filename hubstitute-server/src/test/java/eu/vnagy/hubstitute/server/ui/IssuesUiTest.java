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

  private com.microsoft.playwright.Locator issues() {
    return page.getByRole(AriaRole.LIST, new Page.GetByRoleOptions().setName("Issues"));
  }
}
