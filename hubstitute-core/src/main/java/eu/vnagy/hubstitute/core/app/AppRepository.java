package eu.vnagy.hubstitute.core.app;

import eu.vnagy.hubstitute.core.account.Account;
import io.ebean.Database;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
class AppRepository {

  private final Database database;

  AppRepository(Database database) {
    this.database = database;
  }

  Optional<App> find(long id) {
    return database.find(App.class).where().idEq(id).findOneOrEmpty();
  }

  Optional<App> bySlug(String slug) {
    return database.find(App.class).where().eq("slug", slug).findOneOrEmpty();
  }

  Optional<App> byClientId(String clientId) {
    return database.find(App.class).where().eq("clientId", clientId).findOneOrEmpty();
  }

  boolean nameOrSlugTaken(String name, String slug) {
    return database
        .find(App.class)
        .where()
        .or()
        .ieq("name", name)
        .eq("slug", slug)
        .endOr()
        .exists();
  }

  List<Installation> installations(App app) {
    return database.find(Installation.class).where().eq("app", app).orderBy("id").findList();
  }

  Optional<Installation> installation(App app, long id) {
    return database.find(Installation.class).where().eq("app", app).idEq(id).findOneOrEmpty();
  }

  Optional<Installation> installation(App app, Account account) {
    return database
        .find(Installation.class)
        .where()
        .eq("app", app)
        .eq("account", account)
        .findOneOrEmpty();
  }

  Optional<Installation> installation(long id) {
    return database.find(Installation.class).where().idEq(id).findOneOrEmpty();
  }

  int installationCount(App app) {
    return database.find(Installation.class).where().eq("app", app).findCount();
  }

  /** An account's repositories, by name. */
  List<eu.vnagy.hubstitute.core.repo.Repo> repositories(Account account) {
    return database
        .find(eu.vnagy.hubstitute.core.repo.Repo.class)
        .where()
        .eq("owner", account)
        .orderBy("name")
        .findList();
  }

  void save(Object entity) {
    database.save(entity);
  }
}
