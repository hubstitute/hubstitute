package eu.vnagy.hubstitute.core.actions.secrets;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.actions.secrets.ActionsValue.Kind;
import eu.vnagy.hubstitute.core.repo.Repo;
import io.ebean.Database;
import io.ebean.ExpressionList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
class ActionsValueRepository {

  private final Database database;

  ActionsValueRepository(Database database) {
    this.database = database;
  }

  Optional<ActionsKeyPair> keyPair(Scope scope) {
    return owned(database.find(ActionsKeyPair.class).where(), scope).findOneOrEmpty();
  }

  /** By name. */
  List<ActionsValue> values(Scope scope, Kind kind) {
    return owned(database.find(ActionsValue.class).where().eq("kind", kind), scope)
        .orderBy("name")
        .findList();
  }

  Optional<ActionsValue> value(Scope scope, Kind kind, String name) {
    return owned(database.find(ActionsValue.class).where().eq("kind", kind), scope)
        .eq("name", name)
        .findOneOrEmpty();
  }

  /** An organisation's repositories with these IDs. */
  List<Repo> repositories(Account organization, List<Long> ids) {
    return database
        .find(Repo.class)
        .where()
        .eq("owner", organization)
        .idIn(ids)
        .orderBy("id")
        .findList();
  }

  void save(Object entity) {
    database.save(entity);
  }

  void delete(ActionsValue value) {
    database.delete(value);
  }

  private static <T> ExpressionList<T> owned(ExpressionList<T> where, Scope scope) {
    return scope.repository() != null
        ? where.eq("repository", scope.repository())
        : where.eq("organization", scope.organization());
  }
}
