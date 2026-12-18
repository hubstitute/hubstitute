package eu.vnagy.hubstitute.core.account;

import io.ebean.Database;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class AccountRepository {

  private final Database database;

  public AccountRepository(Database database) {
    this.database = database;
  }

  public Optional<Account> findById(long id) {
    return database.find(Account.class).where().idEq(id).findOneOrEmpty();
  }

  /** Case-insensitive, like GitHub. */
  public Optional<Account> findByLogin(String login) {
    return database
        .find(Account.class)
        .where()
        .eq("loginKey", Account.loginKey(login))
        .findOneOrEmpty();
  }

  /** An organisation by login, case-insensitively. Users aren't organisations. */
  public Optional<Account> findOrganization(String login) {
    return findByLogin(login).filter(Account::isOrganization);
  }

  /** A user by login, case-insensitively. Organisations aren't users. */
  public Optional<Account> findUser(String login) {
    return findByLogin(login).filter(account -> !account.isOrganization());
  }

  /** Case-insensitive. Email addresses aren't unique in the schema, so this takes any match. */
  public boolean existsWithEmail(String email) {
    return database.find(Account.class).where().ieq("email", email).exists();
  }

  /** A user with this email address, case-insensitively: e.g. a commit's author. */
  public Optional<Account> findUserByEmail(String email) {
    return database
        .find(Account.class)
        .where()
        .ieq("email", email)
        .eq("type", AccountType.USER)
        .setMaxRows(1)
        .findList()
        .stream()
        .findFirst();
  }

  public Optional<Account> findByOidcIdentity(String issuer, String subject) {
    return database
        .find(Account.class)
        .where()
        .eq("oidcIssuer", issuer)
        .eq("oidcSubject", subject)
        .findOneOrEmpty();
  }

  public void save(Account account) {
    database.save(account);
  }
}
