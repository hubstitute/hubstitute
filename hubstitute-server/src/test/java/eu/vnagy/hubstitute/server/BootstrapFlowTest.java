package eu.vnagy.hubstitute.server;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Logins;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHOrganization;
import org.kohsuke.github.GitHub;

/**
 * The bootstrap flow of DESIGN.md §5, end to end: a site admin's JWT sets up an organisation and a
 * user, and mints a token. From there, a real GitHub client uses the token like a PAT.
 */
class BootstrapFlowTest extends IntegrationTest {

  @Test
  void fromAnAdminJwtToAClientWithAToken() throws IOException {
    Api api = api();
    Token admin = Token.forUser(Logins.unique("site-admin")).admin();
    String bot = Logins.unique("ci-bot");
    String org = Logins.unique("octo-org");

    assertThat(api.post("/admin/users", json("login", bot), bearer(admin)).status()).isEqualTo(201);
    assertThat(
            api.post("/admin/organizations", json("login", org, "admin", bot), bearer(admin))
                .status())
        .isEqualTo(201);
    String secret =
        api.post(
                "/admin/users/" + bot + "/authorizations",
                json("scopes", List.of("repo", "admin:org")),
                bearer(admin))
            .json()
            .get("token")
            .asString();

    GitHub client = githubWithOAuthToken(secret);
    assertThat(client.getMyself().getLogin()).isEqualTo(bot);
    GHOrganization organization = client.getOrganization(org);
    assertThat(organization.getMembership(bot).getRole().name()).isEqualTo("ADMIN");
  }
}
