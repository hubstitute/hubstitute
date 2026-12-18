package eu.vnagy.hubstitute.server.admin;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Logins;
import eu.vnagy.hubstitute.server.testsupport.Token;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** {@code POST /admin/organizations} (DESIGN.md §5). */
class AdminOrganizationsTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private String owner;

  @BeforeEach
  void setUp() {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.createdUser("owner");
  }

  private Api.Response createOrganization(String body) {
    return api().post("/admin/organizations", body, bearer(bootstrap.admin()));
  }

  @Test
  void aSiteAdminCreatesAnOrganisationWithAnOwner() {
    String login = Logins.unique("octo-org");

    Api.Response response =
        createOrganization(json("login", login, "admin", owner, "profile_name", "Octo Org"));

    assertThat(response.status()).isEqualTo(201);
    JsonNode org = response.json();
    assertThat(org.get("login").asString()).isEqualTo(login);
    assertThat(org.get("url").asString()).isEqualTo(baseUrl() + "/orgs/" + login);
    assertThat(org.get("members_url").asString())
        .isEqualTo(baseUrl() + "/orgs/" + login + "/members{/member}");
    assertThat(org.get("description").isNull()).isTrue();

    JsonNode full = api().get("/orgs/" + login).json();
    assertThat(full.get("id").asLong()).isEqualTo(org.get("id").asLong());
    assertThat(full.get("name").asString()).isEqualTo("Octo Org");

    Api.Response membership =
        api().get("/orgs/" + login + "/memberships/" + owner, bearer(bootstrap.admin()));
    assertThat(membership.json().get("role").asString()).isEqualTo("admin");
  }

  /** Organisations are accounts too, as on GitHub: {@code GET /users/{org}} finds them. */
  @Test
  void anOrganisationIsAlsoAUserOfTypeOrganization() {
    String login = bootstrap.organization("octo-org", owner);

    JsonNode user = api().get("/users/" + login).json();

    assertThat(user.get("type").asString()).isEqualTo("Organization");
    assertThat(user.get("login").asString()).isEqualTo(login);
  }

  @Test
  void nobodyCanLogInAsAnOrganisation() {
    String login = bootstrap.organization("octo-org", owner);

    assertGitHubError(
        api().get("/user", Token.forUser(login)),
        401,
        "The login '%s' already belongs to another account".formatted(login));
  }

  @Test
  void loginAndAdminAreRequired() {
    assertValidationFailed(
        createOrganization(json("admin", owner)), "Organization", "login", "missing_field");
    assertValidationFailed(
        createOrganization(json("login", Logins.unique("octo-org"))),
        "Organization",
        "admin",
        "missing_field");
  }

  @Test
  void anInvalidLoginIsAValidationError() {
    assertValidationFailed(
        createOrganization(json("login", "octo_org", "admin", owner)),
        "Organization",
        "login",
        "invalid");
  }

  @Test
  void theLoginMustNotBelongToAnyAccount() {
    String org = bootstrap.organization("octo-org", owner);

    assertValidationFailed(
        createOrganization(json("login", org.toUpperCase(), "admin", owner)),
        "Organization",
        "login",
        "already_exists");
    assertValidationFailed(
        createOrganization(json("login", owner, "admin", owner)),
        "Organization",
        "login",
        "already_exists");
  }

  @Test
  void theAdminMustBeAnExistingUser() {
    String org = bootstrap.organization("octo-org", owner);

    assertValidationFailed(
        createOrganization(json("login", Logins.unique("octo-org"), "admin", "nobody-here")),
        "Organization",
        "admin",
        "invalid");
    assertValidationFailed(
        createOrganization(json("login", Logins.unique("octo-org"), "admin", org)),
        "Organization",
        "admin",
        "invalid");
  }

  @Test
  void onlySiteAdminsMayCreateOrganisations() {
    assertGitHubError(
        api()
            .post(
                "/admin/organizations",
                json("login", Logins.unique("octo-org"), "admin", owner),
                bearer(Token.forUser(owner))),
        403,
        "Must be a site administrator");
  }
}
