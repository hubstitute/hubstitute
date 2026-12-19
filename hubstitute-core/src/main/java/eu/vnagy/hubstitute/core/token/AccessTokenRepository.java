package eu.vnagy.hubstitute.core.token;

import eu.vnagy.hubstitute.core.account.Account;
import io.ebean.Database;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class AccessTokenRepository {

  private final Database database;

  public AccessTokenRepository(Database database) {
    this.database = database;
  }

  /** The token and its account, in one query: this runs on every token-authenticated request. */
  public Optional<AccessToken> findByHash(String tokenHash) {
    return database
        .find(AccessToken.class)
        .fetch("account")
        .where()
        .eq("tokenHash", tokenHash)
        .findOneOrEmpty();
  }

  public void save(AccessToken token) {
    database.save(token);
  }

  public void delete(long id) {
    database.find(AccessToken.class).where().idEq(id).delete();
  }

  public int deleteAll(Account account, TokenKind kind) {
    return database
        .find(AccessToken.class)
        .where()
        .eq("account", account)
        .eq("kind", kind)
        .delete();
  }
}
