package eu.vnagy.hubstitute.server.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import eu.vnagy.hubstitute.server.testsupport.Api;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class RepositoriesUiTest extends UiTest {

  @Test
  void aUserLogsInCreatesARepositoryEditsAFileAndLogsOut() {
    KeycloakUsers.User alice = KeycloakUsers.create("alice", false);
    logIn(alice);
    String login = alice.username();
    expect(page.getByText(login + " has no repositories yet.")).isVisible();

    link("New repository").click();
    field("Repository name").fill("example-repo");
    field("Description").fill("An example");
    button("Create repository").click();
    expect(heading(login + " / example-repo")).isVisible();

    // "Add a README" is the default: the repository has a first commit.
    files()
        .getByRole(
            AriaRole.LINK,
            new com.microsoft.playwright.Locator.GetByRoleOptions().setName("README.md"))
        .click();
    expect(field("File content")).containsText("# example-repo");

    link("Edit").click();
    field("Content").fill("# example-repo\n\nEdited in the UI.\n");
    field("Commit message").fill("Edit the README");
    button("Commit").click();
    expect(field("File content")).containsText("Edited in the UI.");
    Api.Response readme =
        api().get("/repos/" + login + "/example-repo/contents/README.md", bearer(alice));
    assertThat(decode(readme.json().get("content").asString())).contains("Edited in the UI.");

    // A file in a new directory, through the repository's root.
    link("example-repo").first().click();
    link("Add a file").click();
    field("Path").fill("docs/guide.md");
    field("Content").fill("A guide\n");
    button("Commit").click();
    expect(field("File content")).containsText("A guide");
    link("example-repo").first().click();
    expect(files()).containsText("docs");

    link("Repositories").click();
    expect(page.getByRole(AriaRole.LIST, new Page.GetByRoleOptions().setName("Repositories")))
        .containsText(login + "/example-repo");

    button("Log out").click();
    expect(page.locator("#kc-login")).isVisible();
  }

  private com.microsoft.playwright.Locator files() {
    return page.getByRole(AriaRole.LIST, new Page.GetByRoleOptions().setName("Files"));
  }

  private static String decode(String base64) {
    return new String(Base64.getMimeDecoder().decode(base64), StandardCharsets.UTF_8);
  }
}
