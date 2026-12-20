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

  private com.microsoft.playwright.Locator issues() {
    return page.getByRole(AriaRole.LIST, new Page.GetByRoleOptions().setName("Issues"));
  }
}
