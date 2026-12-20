package eu.vnagy.hubstitute.server.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import eu.vnagy.hubstitute.server.testsupport.Api;
import org.junit.jupiter.api.Test;

class OrganizationsAndTokensUiTest extends UiTest {

  @Test
  void anAdminCreatesAnOrganizationAndARepositoryInIt() {
    KeycloakUsers.User admin = KeycloakUsers.create("admin", true);
    logIn(admin, "orgs");
    expect(page.getByTestId("user-login")).containsText("admin");
    expect(page.getByText(admin.username() + " isn't a member of any organization.")).isVisible();

    String org = "org-" + admin.username().substring(admin.username().indexOf('-') + 1);
    field("Organization name").fill(org);
    button("Create organization").click();
    var orgs = page.getByRole(AriaRole.LIST, new Page.GetByRoleOptions().setName("Organizations"));
    expect(orgs).containsText(org);

    link("Repositories").click();
    link("New repository").click();
    field("Owner").selectOption(org);
    field("Repository name").fill("example-repo");
    field("Private").check();
    button("Create repository").click();
    expect(heading(org + " / example-repo")).isVisible();
    expect(page.getByText("private").first()).isVisible();

    link(org).click();
    expect(page.getByRole(AriaRole.LIST, new Page.GetByRoleOptions().setName("Repositories")))
        .containsText(org + "/example-repo");
  }

  @Test
  void aNonAdminCantCreateOrganizations() {
    KeycloakUsers.User alice = KeycloakUsers.create("alice", false);
    logIn(alice, "orgs");
    expect(page.getByText(alice.username() + " isn't a member of any organization.")).isVisible();
    expect(field("Organization name")).hasCount(0);
  }

  @Test
  void aUserCreatesATokenThatActsAsThem() {
    KeycloakUsers.User alice = KeycloakUsers.create("alice", false);
    logIn(alice);
    link("Tokens").click();
    field("Note").fill("ci");
    field("workflow").uncheck();
    button("Create token").click();
    String token = page.getByTestId("new-token").textContent();
    assertThat(token).startsWith("gho_");

    Api.Response user = api().get("/user", Api.token(token));
    assertThat(user.status()).isEqualTo(200);
    assertThat(user.json().get("login").asString()).isEqualTo(alice.username());
    assertThat(user.header("X-OAuth-Scopes")).isEqualTo("repo");
  }
}
