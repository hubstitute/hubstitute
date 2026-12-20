package eu.vnagy.hubstitute.core.org;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.api.Paginator;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.github.model.OrgMembership;
import eu.vnagy.hubstitute.core.github.model.OrganizationFull;
import eu.vnagy.hubstitute.core.github.model.OrganizationSimple;
import eu.vnagy.hubstitute.core.github.model.OrgsSetMembershipForUserRequest;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class OrganizationsController {

  private final Organizations organizations;
  private final OrganizationRepresentations representations;
  private final ApiUrls urls;

  private final Paginator paginator;

  public OrganizationsController(
      Organizations organizations,
      OrganizationRepresentations representations,
      ApiUrls urls,
      Paginator paginator) {
    this.organizations = organizations;
    this.representations = representations;
    this.urls = urls;
    this.paginator = paginator;
  }

  /** {@code orgs/list-for-authenticated-user} */
  @GetMapping("/user/orgs")
  public ResponseEntity<List<OrganizationSimple>> listForAuthenticatedUser(
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    List<OrganizationSimple> orgs =
        organizations.forUser(caller).stream().map(representations::simple).toList();
    return paginator.page(orgs, perPage, page, request);
  }

  /** {@code orgs/get} */
  @GetMapping("/orgs/{org}")
  public OrganizationFull get(
      @PathVariable String org, @AuthenticationPrincipal AuthenticatedAccount caller) {
    Account organization = organizations.get(org);
    return representations.full(organization, organizations.canAdminister(organization, caller));
  }

  /** {@code orgs/get-membership-for-user} */
  @GetMapping("/orgs/{org}/memberships/{username}")
  public OrgMembership getMembership(
      @PathVariable String org,
      @PathVariable String username,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.membership(organizations.membership(org, username, caller));
  }

  /** {@code orgs/set-membership-for-user}. Without a body, the role is {@code member}. */
  @PutMapping("/orgs/{org}/memberships/{username}")
  public OrgMembership setMembership(
      @PathVariable String org,
      @PathVariable String username,
      @RequestBody(required = false) OrgsSetMembershipForUserRequest request,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    MembershipRole role =
        request != null && request.role() == OrgsSetMembershipForUserRequest.RoleEnum.ADMIN
            ? MembershipRole.ADMIN
            : MembershipRole.MEMBER;
    return representations.membership(organizations.setMembership(org, username, role, caller));
  }

  /** {@code orgs/remove-membership-for-user} */
  @DeleteMapping("/orgs/{org}/memberships/{username}")
  public ResponseEntity<Void> removeMembership(
      @PathVariable String org,
      @PathVariable String username,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    organizations.removeMembership(org, username, caller);
    return ResponseEntity.noContent().build();
  }

  /**
   * {@code orgs/check-membership-for-user}: {@code 204} for a member, {@code 404} otherwise.
   * Callers that aren't members themselves are redirected to the public membership check, as on
   * GitHub. hubstitute has no public memberships (yet), so that check answers {@code 404}.
   */
  @GetMapping("/orgs/{org}/members/{username}")
  public ResponseEntity<Void> checkMembership(
      @PathVariable String org,
      @PathVariable String username,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return organizations
        .isMember(org, username, caller)
        .map(member ->
            member
                ? ResponseEntity.noContent().<Void>build()
                : ResponseEntity.notFound().<Void>build())
        .orElseGet(() ->
            ResponseEntity.status(302)
                .location(urls.apiUri("/orgs/" + org + "/public_members/" + username))
                .build());
  }
}
