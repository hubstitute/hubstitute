package eu.vnagy.hubstitute.server.orgs;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.io.IOException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHMembership;
import org.kohsuke.github.GHOrganization;
import org.kohsuke.github.GitHub;
import tools.jackson.databind.JsonNode;

/**
 * Organisation memberships (DESIGN.md §5): {@code GET}/{@code PUT}/{@code DELETE
 * /orgs/{org}/memberships/{username}} and {@code GET /orgs/{org}/members/{username}}.
 */
class MembershipTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token owner;
  private Token user;
  private String org;

  @BeforeEach
  void setUp() {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    user = bootstrap.loggedInUser("member");
    org = bootstrap.organization("octo-org", login(owner));
  }

  private String login(Token token) {
    return api().get("/user", token).json().get("login").asString();
  }

  private String membership(Token token) {
    return "/orgs/" + org + "/memberships/" + login(token);
  }

  /**
   * hubstitute has no invitations: a new membership is active at once, where GitHub would invite
   * the user and report {@code pending} until they accept.
   */
  @Test
  void anOwnerAddsAMemberWithARealClient() throws IOException {
    GitHub asOwner = github(owner.serialize());
    GHOrganization organization = asOwner.getOrganization(org);

    organization.add(asOwner.getUser(login(user)), GHOrganization.Role.MEMBER);

    GHMembership membership = organization.getMembership(login(user));
    assertThat(membership.getState()).isEqualTo(GHMembership.State.ACTIVE);
    assertThat(membership.getRole()).isEqualTo(GHMembership.Role.MEMBER);
    assertThat(organization.hasMember(asOwner.getUser(login(user)))).isTrue();
  }

  @Test
  void theMembershipRepresentation() {
    bootstrap.addMember(org, login(user), "member");

    Api.Response response = api().get(membership(user), user);

    assertThat(response.status()).isEqualTo(200);
    JsonNode membership = response.json();
    assertThat(membership.get("url").asString()).isEqualTo(baseUrl() + membership(user));
    assertThat(membership.get("state").asString()).isEqualTo("active");
    assertThat(membership.get("role").asString()).isEqualTo("member");
    assertThat(membership.get("organization_url").asString()).isEqualTo(baseUrl() + "/orgs/" + org);
    assertThat(membership.get("organization").get("login").asString()).isEqualTo(org);
    assertThat(membership.get("user").get("login").asString()).isEqualTo(login(user));
  }

  @Test
  void theRoleDefaultsToMemberAndCanBeChanged() {
    Api.Response added = api().put(membership(user), null, bearer(owner));
    assertThat(added.json().get("role").asString()).isEqualTo("member");

    Api.Response promoted = api().put(membership(user), json("role", "admin"), bearer(owner));
    assertThat(promoted.json().get("role").asString()).isEqualTo("admin");

    // Now an owner: may add others.
    Token other = bootstrap.loggedInUser("other");
    assertThat(api().put(membership(other), json("role", "member"), bearer(user)).status())
        .isEqualTo(200);
  }

  @Test
  void anUnknownRoleIsAValidationError() {
    assertValidationFailed(
        api().put(membership(user), json("role", "owner"), bearer(owner)), null, "role", "invalid");
  }

  @Test
  void onlyOwnersAndSiteAdminsManageMembers() {
    bootstrap.addMember(org, login(user), "member");
    Token other = bootstrap.loggedInUser("other");
    String message = "You must be an owner of %s to manage its members.".formatted(org);

    assertGitHubError(api().put(membership(other), null, bearer(user)), 403, message);
    assertGitHubError(api().delete(membership(other), bearer(user)), 403, message);
    assertGitHubError(api().put(membership(other), null), 401, "Requires authentication");
    assertThat(api().put(membership(other), null, bearer(bootstrap.admin())).status())
        .isEqualTo(200);
  }

  @Test
  void onlyUsersCanBeMembers() {
    String otherOrg = bootstrap.organization("other-org", login(owner));

    assertGitHubError(
        api().put("/orgs/" + org + "/memberships/" + otherOrg, null, bearer(owner)),
        404,
        "Not Found");
    assertGitHubError(
        api().put("/orgs/" + org + "/memberships/nobody-here", null, bearer(owner)),
        404,
        "Not Found");
  }

  @Test
  void membersSeeMemberships() {
    bootstrap.addMember(org, login(user), "member");
    Token outsider = bootstrap.loggedInUser("outsider");

    assertThat(api().get("/orgs/" + org + "/memberships/" + login(owner), user).status())
        .isEqualTo(200);
    assertGitHubError(api().get(membership(outsider), user), 404, "Not Found");
    assertGitHubError(
        api().get(membership(user), outsider),
        403,
        "You must be a member of %s to see membership information.".formatted(org));
    assertGitHubError(api().get(membership(user)), 401, "Requires authentication");
  }

  @Test
  void anOwnerRemovesAMember() {
    bootstrap.addMember(org, login(user), "member");

    Api.Response removed = api().delete(membership(user), bearer(owner));

    assertThat(removed.status()).isEqualTo(204);
    assertGitHubError(api().get(membership(user), owner), 404, "Not Found");
    assertGitHubError(api().delete(membership(user), bearer(owner)), 404, "Not Found");
  }

  @Test
  void membersCheckWhetherSomeoneIsAMember() {
    bootstrap.addMember(org, login(user), "member");
    Token outsider = bootstrap.loggedInUser("outsider");

    assertThat(api().get("/orgs/" + org + "/members/" + login(owner), user).status())
        .isEqualTo(204);
    Api.Response notAMember = api().get("/orgs/" + org + "/members/" + login(outsider), user);
    assertThat(notAMember.status()).isEqualTo(404);
    assertThat(notAMember.body()).isEmpty();
  }

  /**
   * As on GitHub, callers who aren't members are sent to the public membership check. hubstitute
   * has no public memberships, so that one answers {@code 404} (not implemented yet).
   */
  @Test
  void othersAreRedirectedToThePublicMembershipCheck() {
    Token outsider = bootstrap.loggedInUser("outsider");
    String publicCheck = "/orgs/" + org + "/public_members/" + login(owner);

    for (Api.Response response :
        new Api.Response[] {
          api().get("/orgs/" + org + "/members/" + login(owner), outsider),
          api().get("/orgs/" + org + "/members/" + login(owner))
        }) {
      assertThat(response.status()).isEqualTo(302);
      assertThat(response.header("Location")).isEqualTo(baseUrl() + publicCheck);
    }
    assertGitHubError(api().get(publicCheck), 404, "Not Found");
  }

  @Test
  void membershipsOfUnknownOrganisationsAreNotFound() {
    assertGitHubError(
        api().get("/orgs/no-such-org/memberships/" + login(user), user), 404, "Not Found");
  }
}
