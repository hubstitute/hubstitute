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
