package eu.vnagy.hubstitute.server.testsupport;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

/**
 * Sets up users, organisations and tokens the way a test environment would (DESIGN.md §5), over the
 * GitHub-shaped admin endpoints, as a site admin.
 */
public final class Bootstrap {

  private final Api api;
  private final Token admin = Token.forUser(Logins.unique("site-admin")).admin();

  public Bootstrap(Api api) {
    this.api = api;
  }

  /** The site admin's JWT. */
  public Token admin() {
    return admin;
  }

  /** A user who has logged in once, and their JWT. */
  public Token loggedInUser(String loginPrefix) {
    Token token = Token.forUser(Logins.unique(loginPrefix));
    assertThat(api.get("/user", token).status()).isEqualTo(200);
    return token;
  }

  /** The login of a token's user. */
  public String login(Token token) {
    return api.get("/user", token).json().get("login").asString();
  }

  /** A user a site admin created, who hasn't logged in yet. Returns the login. */
  public String createdUser(String loginPrefix) {
    String login = Logins.unique(loginPrefix);
    Api.Response response = api.post("/admin/users", json("login", login), bearer(admin));
    assertThat(response.status()).as(response.body()).isEqualTo(201);
    return login;
  }

  /** An organisation owned by {@code ownerLogin}. Returns its login. */
  public String organization(String loginPrefix, String ownerLogin) {
    String login = Logins.unique(loginPrefix);
    Api.Response response =
        api.post("/admin/organizations", json("login", login, "admin", ownerLogin), bearer(admin));
    assertThat(response.status()).as(response.body()).isEqualTo(201);
    return login;
  }

  public void addMember(String org, String login, String role) {
    Api.Response response =
        api.put("/orgs/" + org + "/memberships/" + login, json("role", role), bearer(admin));
    assertThat(response.status()).as(response.body()).isEqualTo(200);
  }

  /** A new hubstitute token for the user, minted by the site admin. */
  public String tokenFor(String login, String... scopes) {
    Api.Response response =
        api.post(
            "/admin/users/" + login + "/authorizations",
            json("scopes", List.of(scopes)),
            bearer(admin));
    assertThat(response.status()).as(response.body()).isEqualTo(201);
    return response.json().get("token").asString();
  }
}
