package eu.vnagy.hubstitute.core.repo;

import eu.vnagy.hubstitute.core.account.Account;
import io.ebean.Database;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@org.springframework.stereotype.Repository
public class RepoRepository {

  private final Database database;

  public RepoRepository(Database database) {
    this.database = database;
  }

  /** By owner login and name, both case-insensitively, as on GitHub. */
  public Optional<Repo> find(String ownerLogin, String name) {
    return database
        .find(Repo.class)
        .fetch("owner")
        .where()
        .eq("owner.loginKey", Account.loginKey(ownerLogin))
        .eq("nameKey", Repo.nameKey(name))
        .findOneOrEmpty();
  }

  /** The repositories of these owners, with their owners. */
  public List<Repo> ownedBy(Collection<Account> owners) {
    if (owners.isEmpty()) {
      return List.of();
    }
    return database.find(Repo.class).fetch("owner").where().in("owner", owners).findList();
  }

  public Optional<Repo> findById(long id) {
    return database.find(Repo.class).fetch("owner").where().idEq(id).findOneOrEmpty();
  }

  /** Of the given IDs, those that have a repository. */
  public Set<Long> existingIds(Set<Long> ids) {
    if (ids.isEmpty()) {
      return Set.of();
    }
    return Set.copyOf(database.find(Repo.class).where().idIn(ids).findIds());
  }

  public int count(Account owner, RepoVisibility visibility) {
    return database
        .find(Repo.class)
        .where()
        .eq("owner", owner)
        .eq("visibility", visibility)
        .findCount();
  }

  /**
   * Records a push. An update query, so that it doesn't count as a change to the repository's
   * metadata ({@code updated_at}, the optimistic-locking version).
   */
  public void setPushedAt(long id, Instant pushedAt) {
    database.update(Repo.class).set("pushedAt", pushedAt).where().idEq(id).update();
  }

  /**
   * Counts the repository's issue number up and returns the new number. The update locks the
   * repository's row until the transaction ends, so concurrent issues get distinct numbers. Like
   * {@link #setPushedAt}, it doesn't count as a change to the repository's metadata.
   */
  public int nextIssueNumber(long id) {
    database
        .update(Repo.class)
        .setRaw("lastIssueNumber = lastIssueNumber + 1")
        .where()
        .idEq(id)
        .update();
    return database
        .find(Repo.class)
        .select("lastIssueNumber")
        .where()
        .idEq(id)
        .<Integer>findSingleAttribute();
  }

  public void save(Repo repo) {
    database.save(repo);
  }

  public void delete(Repo repo) {
    database.delete(repo);
  }
}
