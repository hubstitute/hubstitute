package eu.vnagy.hubstitute.server.users;

import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Logins;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHFileNotFoundException;
import org.kohsuke.github.GHMyself;
import org.kohsuke.github.GHUser;
import tools.jackson.databind.JsonNode;

/** {@code GET /users/{username}}. */
class UserByUsernameTest extends IntegrationTest {

  @Test
  void anyoneCanReadAUser() throws IOException {
    String login = Logins.unique("alice");
    GHMyself me = github(Token.forUser(login).claim("name", "Alice").serialize()).getMyself();

    GHUser user = anonymousGithub().getUser(login);

    assertThat(user.getId()).isEqualTo(me.getId());
    assertThat(user.getLogin()).isEqualTo(login);
    assertThat(user.getName()).isEqualTo("Alice");
    assertThat(user.getType()).isEqualTo("User");
  }

  @Test
  void loginsAreCaseInsensitive() throws IOException {
    String login = Logins.unique("Bob");
    github(Token.forUser(login).serialize()).getMyself();

    JsonNode user = api().get("/users/" + login.toLowerCase()).json();

    // The stored spelling wins, as on GitHub.
    assertThat(user.get("login").asString()).isEqualTo(login);
  }

  @Test
  void thePublicViewHidesTheEmailAddressAndPrivateCounts() throws IOException {
    String login = Logins.unique("carol");
    github(Token.forUser(login).claim("email", "carol@example.com").serialize()).getMyself();

    Api.Response response = api().get("/users/" + login);

    assertThat(response.status()).isEqualTo(200);
    JsonNode user = response.json();
    assertThat(user.get("user_view_type").asString()).isEqualTo("public");
    // hubstitute has no "public email" setting: the address stays private.
    assertThat(user.get("email").isNull()).isTrue();
    assertThat(user.has("private_gists")).isFalse();
    assertThat(user.has("two_factor_authentication")).isFalse();
  }

  @Test
  void anAdminIsShownAsSiteAdminToOthers() throws IOException {
    String login = Logins.unique("dave");
    github(Token.forUser(login).admin().serialize()).getMyself();

    assertThat(anonymousGithub().getUser(login).isSiteAdmin()).isTrue();
  }

  @Test
  void anUnknownUserIsNotFound() {
    assertGitHubError(api().get("/users/" + Logins.unique("nobody")), 404, "Not Found");
    assertThatThrownBy(() -> anonymousGithub().getUser(Logins.unique("nobody")))
        .isInstanceOf(GHFileNotFoundException.class);
  }
}
