package eu.vnagy.hubstitute.core.account;

import io.ebean.DuplicateKeyException;
import jakarta.persistence.OptimisticLockException;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Just-in-time users (DESIGN.md §5): the first valid token of an (issuer, subject) pair creates the
 * user, or claims the user a site admin created with that login. Later tokens update the login,
 * name, email and admin flag when they changed. A login change works like a GitHub rename: the ID
 * stays.
 */
@Service
public class AccountProvisioning {

  /**
   * Two first requests of the same new user can race. The loser either hits a unique constraint on
   * insert, or, if the winner committed between the loser's two lookups, takes the winner's row for
   * another account with the same login. Either way, a retry in a new transaction finds the
   * winner's row by subject. A real login conflict fails on every attempt.
   */
  private static final int ATTEMPTS = 3;

  private final AccountRepository accounts;
  private final TransactionTemplate transactions;

  public AccountProvisioning(AccountRepository accounts, TransactionTemplate transactions) {
    this.accounts = accounts;
    this.transactions = transactions;
  }

  /**
   * Returns the account of the identity, creating or updating it.
   *
   * @throws LoginTakenException when another account has the login
   */
  public Account provision(OidcIdentity identity) {
    for (int attempt = 1; ; attempt++) {
      try {
        return transactions.execute(_ -> provisionOnce(identity));
      } catch (DuplicateKeyException | OptimisticLockException | LoginTakenException e) {
        if (attempt == ATTEMPTS) {
          throw e;
        }
      }
    }
  }

  private Account provisionOnce(OidcIdentity identity) {
    Optional<Account> known = accounts.findByOidcIdentity(identity.issuer(), identity.subject());
    Optional<Account> claimed = known.isPresent() ? Optional.empty() : unclaimedUser(identity);
    Account account = known.or(() -> claimed).orElseGet(() -> newUser(identity));

    boolean isNew = account.getId() == null;
    if (isNew || !identity.login().equals(account.getLogin())) {
      accounts
          .findByLogin(identity.login())
          .filter(other -> isNew || !other.getId().equals(account.getId()))
          .ifPresent(_ -> {
            throw new LoginTakenException(identity.login());
          });
    }

    boolean changed = isNew || claimed.isPresent();
    if (!identity.login().equals(account.getLogin())) {
      account.setLogin(identity.login());
      changed = true;
    }
    if (!Objects.equals(identity.name(), account.getName())) {
      account.setName(identity.name());
      changed = true;
    }
    if (!Objects.equals(identity.email(), account.getEmail())) {
      account.setEmail(identity.email());
      changed = true;
    }
    if (identity.siteAdmin() != account.isSiteAdmin()) {
      account.setSiteAdmin(identity.siteAdmin());
      changed = true;
    }
    if (changed) {
      accounts.save(account);
    }
    return account;
  }

  /** Two first logins racing for the same user: the loser's save fails on the version check. */
  private Optional<Account> unclaimedUser(OidcIdentity identity) {
    return accounts
        .findByLogin(identity.login())
        .filter(Account::isUnclaimedUser)
        .map(account -> {
          account.setOidcIdentity(identity.issuer(), identity.subject());
          return account;
        });
  }

  private static Account newUser(OidcIdentity identity) {
    Account account = new Account(AccountType.USER, identity.login());
    account.setOidcIdentity(identity.issuer(), identity.subject());
    return account;
  }
}
