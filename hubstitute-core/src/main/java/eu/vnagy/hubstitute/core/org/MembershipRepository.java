package eu.vnagy.hubstitute.core.org;

import eu.vnagy.hubstitute.core.account.Account;
import io.ebean.Database;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public class MembershipRepository {

  private final Database database;

  public MembershipRepository(Database database) {
    this.database = database;
  }

  public Optional<Membership> find(Account organization, Account user) {
    return find(organization, user.getId());
  }

  public Optional<Membership> find(Account organization, long userId) {
    return database
        .find(Membership.class)
        .where()
        .eq("organization", organization)
        .eq("user.id", userId)
        .findOneOrEmpty();
  }

  public void save(Membership membership) {
    database.save(membership);
  }

  public void delete(Membership membership) {
    database.delete(membership);
  }
}
