package eu.vnagy.hubstitute.core.repo;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.account.AccountRepository;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.GitStorage;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Who a commit is by, both ways: the identity hubstitute writes for a user, and the user a commit's
 * email address belongs to.
 *
 * <p>Users without a name or email address commit with their login and a "noreply" address, {@code
 * {login}@users.noreply.localhost}, as GitHub does with its own noreply domain. Such commits link
 * back to the user.
 */
@Component
public class GitIdentities {

  /** Under RFC 2606's {@code localhost}: no real domain, and a valid email address. */
  private static final String NOREPLY_DOMAIN = "@users.noreply.localhost";

  private final AccountRepository accounts;

  public GitIdentities(AccountRepository accounts) {
    this.accounts = accounts;
  }

  /** The caller (signed in: these are for writes) as a git author or committer. */
  public GitStorage.Person of(AuthenticatedAccount caller, Instant when) {
    return of(
        accounts.findById(caller.id()).orElseThrow(ApiException::requiresAuthentication), when);
  }

  public static GitStorage.Person of(Account account, Instant when) {
    return new GitStorage.Person(
        account.getName() != null ? account.getName() : account.getLogin(),
        account.getEmail() != null ? account.getEmail() : noreplyEmail(account.getLogin()),
        when);
  }

  public static String noreplyEmail(String login) {
    return login + NOREPLY_DOMAIN;
  }

  /** The user whose email address this is, or whose noreply address. */
  public Optional<Account> user(String email) {
    Optional<Account> user = accounts.findUserByEmail(email);
    if (user.isEmpty() && email.endsWith(NOREPLY_DOMAIN)) {
      return accounts.findUser(email.substring(0, email.length() - NOREPLY_DOMAIN.length()));
    }
    return user;
  }
}
