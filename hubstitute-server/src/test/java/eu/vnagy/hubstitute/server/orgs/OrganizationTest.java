package eu.vnagy.hubstitute.server.orgs;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.io.IOException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHOrganization;
import tools.jackson.databind.JsonNode;

/** {@code GET /orgs/{org}}. */
class OrganizationTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token owner;
  private String org;

  @BeforeEach
  void setUp() {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    org = bootstrap.organization("octo-org", login(owner));
  }

  private String login(Token token) {
    return api().get("/user", token).json().get("login").asString();
  }

  @Test
  void aRealClientReadsTheOrganisation() throws IOException {
    GHOrganization organization = anonymousGithub().getOrganization(org);

    assertThat(organization.getLogin()).isEqualTo(org);
    assertThat(organization.getHtmlUrl()).hasToString(baseUrl() + "/" + org);
    assertThat(organization.getPublicRepoCount()).isZero();
  }

  /** Like on GitHub, private details are for owners: the others see them as null or not at all. */
  @Test
  void anyoneSeesThePublicView() {
    JsonNode anonymous = api().get("/orgs/" + org).json();
    assertThat(anonymous.get("type").asString()).isEqualTo("Organization");
    assertThat(anonymous.has("total_private_repos")).isFalse();
    assertThat(anonymous.get("two_factor_requirement_enabled").isNull()).isTrue();

    Token member = bootstrap.loggedInUser("member");
    bootstrap.addMember(org, login(member), "member");
    assertThat(api().get("/orgs/" + org, member).json().has("total_private_repos")).isFalse();
  }

  @Test
  void ownersAndSiteAdminsSeeTheFullView() {
    for (Token token : new Token[] {owner, bootstrap.admin()}) {
      JsonNode full = api().get("/orgs/" + org, token).json();
      assertThat(full.get("total_private_repos").asInt()).isZero();
      assertThat(full.get("default_repository_permission").asString()).isEqualTo("read");
      assertThat(full.get("two_factor_requirement_enabled").asBoolean()).isFalse();
    }
  }

  @Test
  void loginsAreCaseInsensitive() {
    assertThat(api().get("/orgs/" + org.toUpperCase()).json().get("login").asString())
        .isEqualTo(org);
  }

  @Test
  void usersAndUnknownLoginsAreNotOrganisations() {
    assertGitHubError(api().get("/orgs/" + login(owner)), 404, "Not Found");
    assertGitHubError(api().get("/orgs/no-such-org", bearer(owner)), 404, "Not Found");
  }
}
