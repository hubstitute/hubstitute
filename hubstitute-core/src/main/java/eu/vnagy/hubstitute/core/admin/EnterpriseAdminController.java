package eu.vnagy.hubstitute.core.admin;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.account.AccountRepository;
import eu.vnagy.hubstitute.core.account.UserRepresentations;
import eu.vnagy.hubstitute.core.account.Users;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.github.model.ghes.Authorization;
import eu.vnagy.hubstitute.core.github.model.ghes.EnterpriseAdminCreateImpersonationOAuthTokenRequest;
import eu.vnagy.hubstitute.core.github.model.ghes.EnterpriseAdminCreateOrgRequest;
import eu.vnagy.hubstitute.core.github.model.ghes.EnterpriseAdminCreateUserRequest;
import eu.vnagy.hubstitute.core.github.model.ghes.OrganizationSimple;
import eu.vnagy.hubstitute.core.github.model.ghes.SimpleUser;
import eu.vnagy.hubstitute.core.org.OrganizationRepresentations;
import eu.vnagy.hubstitute.core.org.Organizations;
import eu.vnagy.hubstitute.core.token.AuthorizationRepresentations;
import eu.vnagy.hubstitute.core.token.TokenKind;
import eu.vnagy.hubstitute.core.token.Tokens;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * GitHub Enterprise Server's site-admin endpoints that bootstrapping needs (DESIGN.md §5). Only
 * site admins get here: {@code SecurityConfiguration} guards {@code /admin/**}.
 */
@RestController
public class EnterpriseAdminController {

  private final Users users;
  private final Organizations organizations;
  private final AccountRepository accounts;
  private final Tokens tokens;
  private final UserRepresentations userRepresentations;
  private final OrganizationRepresentations organizationRepresentations;
  private final AuthorizationRepresentations authorizationRepresentations;

  public EnterpriseAdminController(
      Users users,
      Organizations organizations,
      AccountRepository accounts,
      Tokens tokens,
      UserRepresentations userRepresentations,
      OrganizationRepresentations organizationRepresentations,
      AuthorizationRepresentations authorizationRepresentations) {
    this.users = users;
    this.organizations = organizations;
    this.accounts = accounts;
    this.tokens = tokens;
    this.userRepresentations = userRepresentations;
    this.organizationRepresentations = organizationRepresentations;
    this.authorizationRepresentations = authorizationRepresentations;
  }

  /** {@code enterprise-admin/create-user} */
  @PostMapping("/admin/users")
  @ResponseStatus(HttpStatus.CREATED)
  public SimpleUser createUser(@RequestBody EnterpriseAdminCreateUserRequest request) {
    Account user =
        users.create(request.login(), request.email(), Boolean.TRUE.equals(request.suspended()));
    return userRepresentations.ghesSimpleUser(user);
  }

  /** {@code enterprise-admin/create-org} */
  @PostMapping("/admin/organizations")
  @ResponseStatus(HttpStatus.CREATED)
  public OrganizationSimple createOrganization(
      @RequestBody EnterpriseAdminCreateOrgRequest request) {
    Account org = organizations.create(request.login(), request.admin(), request.profileName());
    return organizationRepresentations.ghesSimple(org);
  }

  /**
   * {@code enterprise-admin/create-impersonation-o-auth-token}: a token for the user. GitHub
   * Enterprise Server returns an existing token with the same scopes ({@code 200}); hubstitute only
   * keeps hashes, so it always creates a new one ({@code 201}). Missing {@code scopes} mean none.
   */
  @PostMapping("/admin/users/{username}/authorizations")
  @ResponseStatus(HttpStatus.CREATED)
  public Authorization createImpersonationToken(
      @PathVariable String username,
      @RequestBody EnterpriseAdminCreateImpersonationOAuthTokenRequest request) {
    Account user = accounts.findUser(username).orElseThrow(ApiException::notFound);
    return authorizationRepresentations.created(
        tokens.create(
            user,
            TokenKind.IMPERSONATION,
            new Tokens.Description(request.scopes(), null, null, null)));
  }

  /** {@code enterprise-admin/delete-impersonation-o-auth-token}: all the user's such tokens. */
  @DeleteMapping("/admin/users/{username}/authorizations")
  public ResponseEntity<Void> deleteImpersonationTokens(@PathVariable String username) {
    Account user = accounts.findUser(username).orElseThrow(ApiException::notFound);
    tokens.deleteAll(user, TokenKind.IMPERSONATION);
    return ResponseEntity.noContent().build();
  }
}
