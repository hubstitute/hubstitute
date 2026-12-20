package eu.vnagy.hubstitute.core.org;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.account.AccountRepository;
import eu.vnagy.hubstitute.core.account.AccountType;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import io.ebean.DuplicateKeyException;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Organisations and their memberships (DESIGN.md §5).
 *
 * <p>Who may do what, as on GitHub: anyone may read an organisation; members may read memberships;
 * owners manage them. Site admins may do everything an owner may.
 */
@Service
public class Organizations {

  private static final String RESOURCE = "Organization";

  private final AccountRepository accounts;
  private final MembershipRepository memberships;

  public Organizations(AccountRepository accounts, MembershipRepository memberships) {
    this.accounts = accounts;
    this.memberships = memberships;
  }

  /** {@code POST /admin/organizations}: the organisation, with {@code admin} as its owner. */
  @Transactional
  public Account create(String login, String adminLogin, String profileName) {
    if (login == null) {
      throw ApiException.validationFailed(FieldError.missing(RESOURCE, "login"));
    }
    if (adminLogin == null) {
      throw ApiException.validationFailed(FieldError.missing(RESOURCE, "admin"));
    }
    if (!Account.isValidLogin(login)) {
      throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "login"));
    }
    Account admin =
        accounts
            .findUser(adminLogin)
            .orElseThrow(
                () -> ApiException.validationFailed(FieldError.invalid(RESOURCE, "admin")));
    Account org = new Account(AccountType.ORGANIZATION, login);
    org.setName(profileName);
    try {
      accounts.save(org);
    } catch (DuplicateKeyException e) {
      // The login belongs to a user or an organisation: logins are unique across both.
      throw ApiException.validationFailed(FieldError.alreadyExists(RESOURCE, "login"));
    }
    memberships.save(new Membership(org, admin, MembershipRole.ADMIN));
    return org;
  }

  /**
   * {@code GET /user/orgs}: the organisations the caller is a member of, oldest first. A person's
   * credential only, as on GitHub.
   */
  @Transactional(readOnly = true)
  public List<Account> forUser(AuthenticatedAccount caller) {
    if (caller == null) {
      throw ApiException.requiresAuthentication();
    }
    if (!caller.personal()) {
      throw ApiException.forbidden("Resource not accessible by integration");
    }
    return memberships.ofUser(caller.id()).stream().map(Membership::getOrganization).toList();
  }

  @Transactional(readOnly = true)
  public Account get(String login) {
    return accounts.findOrganization(login).orElseThrow(ApiException::notFound);
  }

  /**
   * Owners and site admins see an organisation's private details. A workflow's {@code GITHUB_TOKEN}
   * doesn't, whoever its actor is: it works for its run's repository only (DESIGN.md §5).
   */
  @Transactional(readOnly = true)
  public boolean canAdminister(Account org, AuthenticatedAccount caller) {
    return caller != null
        && caller.personal()
        && (caller.siteAdmin()
            || memberships.find(org, caller.id()).map(Membership::isOwner).orElse(false));
  }

  @Transactional(readOnly = true)
  public boolean canSeeMembers(Account org, AuthenticatedAccount caller) {
    return caller != null && (caller.siteAdmin() || memberships.find(org, caller.id()).isPresent());
  }

  /** {@code GET /orgs/{org}/memberships/{username}}: for members of the organisation. */
  @Transactional(readOnly = true)
  public Membership membership(String orgLogin, String username, AuthenticatedAccount caller) {
    Account org = get(orgLogin);
    requireCaller(caller);
    if (!canSeeMembers(org, caller)) {
      throw ApiException.forbidden(
          "You must be a member of %s to see membership information.".formatted(org.getLogin()));
    }
    return findMembership(org, username).orElseThrow(ApiException::notFound);
  }

  /**
   * {@code PUT /orgs/{org}/memberships/{username}}: adds the user, or changes their role. The
   * membership is active at once, where GitHub would invite the user first.
   */
  @Transactional
  public Membership setMembership(
      String orgLogin, String username, MembershipRole role, AuthenticatedAccount caller) {
    Account org = get(orgLogin);
    requireOwner(org, caller);
    Account user = accounts.findUser(username).orElseThrow(ApiException::notFound);
    Membership membership =
        memberships.find(org, user).orElseGet(() -> new Membership(org, user, role));
    membership.setRole(role);
    memberships.save(membership);
    return membership;
  }

  /** {@code DELETE /orgs/{org}/memberships/{username}}. */
  @Transactional
  public void removeMembership(String orgLogin, String username, AuthenticatedAccount caller) {
    Account org = get(orgLogin);
    requireOwner(org, caller);
    memberships.delete(findMembership(org, username).orElseThrow(ApiException::notFound));
  }

  /**
   * {@code GET /orgs/{org}/members/{username}}: whether the user is a member. Empty when the caller
   * may not know: GitHub then redirects to the public membership check.
   */
  @Transactional(readOnly = true)
  public Optional<Boolean> isMember(String orgLogin, String username, AuthenticatedAccount caller) {
    Account org = get(orgLogin);
    if (!canSeeMembers(org, caller)) {
      return Optional.empty();
    }
    return Optional.of(findMembership(org, username).isPresent());
  }

  private Optional<Membership> findMembership(Account org, String username) {
    return accounts.findUser(username).flatMap(user -> memberships.find(org, user));
  }

  private void requireOwner(Account org, AuthenticatedAccount caller) {
    requireCaller(caller);
    if (!canAdminister(org, caller)) {
      throw ApiException.forbidden(
          "You must be an owner of %s to manage its members.".formatted(org.getLogin()));
    }
  }

  private static void requireCaller(AuthenticatedAccount caller) {
    if (caller == null) {
      throw ApiException.requiresAuthentication();
    }
  }
}
