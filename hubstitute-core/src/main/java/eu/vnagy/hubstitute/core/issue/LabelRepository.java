package eu.vnagy.hubstitute.core.issue;

import eu.vnagy.hubstitute.core.repo.Repo;
import io.ebean.Database;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
class LabelRepository {

  private final Database database;

  LabelRepository(Database database) {
    this.database = database;
  }

  List<Label> all(Repo repo) {
    return database
        .find(Label.class)
        .where()
        .eq("repository", repo)
        .orderBy("nameKey, name")
        .findList();
  }

  Optional<Label> find(Repo repo, String name) {
    return database
        .find(Label.class)
        .where()
        .eq("repository", repo)
        .eq("nameKey", Label.key(name))
        .findOneOrEmpty();
  }

  /** The labels these names name, once each; those the repository doesn't have are made. */
  List<Label> findOrCreate(Repo repo, List<String> names) {
    java.util.Map<String, Label> labels = new java.util.LinkedHashMap<>();
    for (String name : names) {
      labels.computeIfAbsent(
          Label.key(name),
          key ->
              find(repo, name)
                  .orElseGet(() -> {
                    Label label = new Label(repo, name, Label.DEFAULT_COLOR, null);
                    database.save(label);
                    return label;
                  }));
    }
    return List.copyOf(labels.values());
  }

  void save(Label label) {
    database.save(label);
  }

  void delete(Label label) {
    database.delete(label);
  }
}
