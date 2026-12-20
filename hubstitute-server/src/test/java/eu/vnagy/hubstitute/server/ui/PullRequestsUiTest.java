package eu.vnagy.hubstitute.server.ui;

import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class PullRequestsUiTest extends UiTest {

  @Test
  void aUserOpensAndMergesAPullRequest() {
    KeycloakUsers.User alice = KeycloakUsers.create("alice", false);
    String repo = "/repos/" + alice.username() + "/example-repo";
    api().post("/user/repos", json("name", "example-repo", "auto_init", true), bearer(alice));
    String main =
        api()
            .get(repo + "/git/ref/heads/main", bearer(alice))
            .json()
            .get("object")
            .get("sha")
            .asString();
    assertThat(
            api()
                .post(
                    repo + "/git/refs",
                    json("ref", "refs/heads/feature", "sha", main),
                    bearer(alice))
                .status())
        .isEqualTo(201);
    assertThat(
            api()
                .put(
                    repo + "/contents/feature.txt",
                    json(
                        "message", "Add a feature",
                        "branch", "feature",
                        "content", base64("A feature\n")),
                    bearer(alice))
                .status())
        .isEqualTo(201);

    logIn(alice, repo.substring(1) + "/pulls");
    expect(page.getByText("No open pull requests.")).isVisible();
    link("New pull request").click();
    field("Head branch").selectOption("feature");
    field("Title").fill("Add a feature");
    button("Create pull request").click();
    expect(heading("Add a feature #1")).isVisible();
    expect(page.getByText("This branch has no conflicts with the base branch.")).isVisible();

    button("Merge pull request").click();
    expect(page.getByText("Merged", new Page.GetByTextOptions().setExact(false)).first())
        .isVisible();
    assertThat(api().get(repo + "/pulls/1/merge", bearer(alice)).status()).isEqualTo(204);
    assertThat(api().get(repo + "/contents/feature.txt?ref=main", bearer(alice)).status())
        .isEqualTo(200);

    link("Pull requests").click();
    button("Closed").click();
    expect(page.getByRole(AriaRole.LIST, new Page.GetByRoleOptions().setName("Pull requests")))
        .containsText("merged");
  }

  private static String base64(String text) {
    return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
  }
}
