package eu.vnagy.hubstitute.core.org;

import static eu.vnagy.hubstitute.core.account.UserRepresentations.timestamp;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.account.UserRepresentations;
import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.github.model.OrgMembership;
import eu.vnagy.hubstitute.core.github.model.OrganizationFull;
import eu.vnagy.hubstitute.core.github.model.OrganizationSimple;
import eu.vnagy.hubstitute.core.repo.RepoVisibility;
import java.net.URI;
import org.springframework.stereotype.Component;

/**
 * Turns organisations and memberships into GitHub's representations.
 *
 * <p>As for users, what hubstitute doesn't model yet is constant: counts other than repositories
 * are 0, settings have GitHub's defaults for a new organisation. Organisation IDs are 32-bit in
 * GitHub's description.
 */
@Component
public class OrganizationRepresentations {

  private final ApiUrls urls;
  private final UserRepresentations users;

  public OrganizationRepresentations(ApiUrls urls, UserRepresentations users) {
    this.urls = urls;
    this.users = users;
  }

  private record Links(
      URI url,
      URI repos,
      URI events,
      String hooks,
      String issues,
      String members,
      String publicMembers,
      String avatar) {}

  private Links links(Account org) {
    String path = "/orgs/" + org.getLogin();
    return new Links(
        urls.apiUri(path),
        urls.apiUri(path + "/repos"),
        urls.apiUri(path + "/events"),
        urls.api(path + "/hooks"),
        urls.api(path + "/issues"),
        urls.api(path + "/members{/member}"),
        urls.api(path + "/public_members{/member}"),
        users.avatarUrl(org).toString());
  }

  public OrganizationSimple simple(Account org) {
    Links l = links(org);
    return new OrganizationSimple(
        org.getLogin(),
        Math.toIntExact(org.getId()),
        UserRepresentations.nodeId(org),
        l.url(),
        l.repos(),
        l.events(),
        l.hooks(),
        l.issues(),
        l.members(),
        l.publicMembers(),
        l.avatar(),
        null);
  }

  /** The same, as GitHub Enterprise Server's description has it (same schema). */
  public eu.vnagy.hubstitute.core.github.model.ghes.OrganizationSimple ghesSimple(Account org) {
    OrganizationSimple o = simple(org);
    return new eu.vnagy.hubstitute.core.github.model.ghes.OrganizationSimple(
        o.login(),
        o.id(),
        o.nodeId(),
        o.url(),
        o.reposUrl(),
        o.eventsUrl(),
        o.hooksUrl(),
        o.issuesUrl(),
        o.membersUrl(),
        o.publicMembersUrl(),
        o.avatarUrl(),
        o.description());
  }

  /**
   * {@code GET /orgs/{org}}. Owners (and site admins) also see the organisation's private details
   * and settings, as on GitHub; everyone else gets them as {@code null} or not at all.
   */
  public OrganizationFull full(Account org, boolean ownerView) {
    Links l = links(org);
    Integer zero = ownerView ? 0 : null;
    Boolean yes = ownerView ? Boolean.TRUE : null;
    Boolean no = ownerView ? Boolean.FALSE : null;
    Integer privateRepos = ownerView ? users.repositories(org, RepoVisibility.PRIVATE) : null;
    return new OrganizationFull(
        org.getLogin(),
        Math.toIntExact(org.getId()),
        UserRepresentations.nodeId(org),
        l.url(),
        l.repos(),
        l.events(),
        l.hooks(),
        l.issues(),
        l.members(),
        l.publicMembers(),
        l.avatar(),
        null,
        org.getName(),
        null,
        null,
        null,
        null,
        null,
        false,
        true,
        true,
        users.repositories(org, RepoVisibility.PUBLIC),
        0,
        0,
        0,
        urls.htmlUri("/" + org.getLogin()),
        org.getType().gitHubName(),
        privateRepos,
        privateRepos,
        zero,
        zero,
        zero,
        null,
        null,
        ownerView ? "read" : null,
        ownerView ? "main" : null,
        yes,
        no,
        ownerView ? "all" : null,
        yes,
        yes,
        no,
        yes,
        yes,
        yes,
        yes,
        yes,
        yes,
        yes,
        no,
        no,
        yes,
        yes,
        no,
        no,
        no,
        no,
        no,
        no,
        no,
        no,
        null,
        timestamp(org.getCreatedAt()),
        timestamp(org.getUpdatedAt()),
        null,
        no);
  }

  /** A membership. Always {@code active}: hubstitute has no invitations. */
  public OrgMembership membership(Membership membership) {
    Account org = membership.getOrganization();
    Account user = membership.getUser();
    return new OrgMembership(
        urls.apiUri("/orgs/" + org.getLogin() + "/memberships/" + user.getLogin()),
        OrgMembership.StateEnum.ACTIVE,
        membership.isOwner() ? OrgMembership.RoleEnum.ADMIN : OrgMembership.RoleEnum.MEMBER,
        true,
        null,
        urls.apiUri("/orgs/" + org.getLogin()),
        simple(org),
        users.simpleUser(user),
        null);
  }
}
