package eu.vnagy.hubstitute.core.release;

import eu.vnagy.hubstitute.core.repo.Repo;
import io.ebean.Database;
import io.ebean.ExpressionList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
class ReleaseRepository {

  private final Database database;

  ReleaseRepository(Database database) {
    this.database = database;
  }

  /** Newest first; drafts only if asked for. */
  List<Release> releases(Repo repo, boolean drafts) {
    return visible(repo, drafts).orderBy("createdAt desc, id desc").findList();
  }

  Optional<Release> release(Repo repo, long id, boolean drafts) {
    return visible(repo, drafts).idEq(id).findOneOrEmpty();
  }

  Optional<Release> byTag(Repo repo, String tag, boolean drafts) {
    return visible(repo, drafts).eq("tagName", tag).findOneOrEmpty();
  }

  /** The latest: the newest that is neither a draft nor a prerelease. */
  Optional<Release> latest(Repo repo) {
    return visible(repo, false)
        .eq("prerelease", false)
        .orderBy("createdAt desc, id desc")
        .setMaxRows(1)
        .findOneOrEmpty();
  }

  /** Any release with the tag, a draft too: tags are unique among releases. */
  boolean tagTaken(Repo repo, String tag, Long except) {
    ExpressionList<Release> where =
        database.find(Release.class).where().eq("repository", repo).eq("tagName", tag);
    if (except != null) {
      where.ne("id", except);
    }
    return where.exists();
  }

  List<ReleaseAsset> assets(Release release) {
    return database
        .find(ReleaseAsset.class)
        .where()
        .eq("release", release)
        .orderBy("id")
        .findList();
  }

  Optional<ReleaseAsset> asset(Repo repo, long id) {
    return database
        .find(ReleaseAsset.class)
        .where()
        .eq("release.repository", repo)
        .idEq(id)
        .findOneOrEmpty();
  }

  Optional<ReleaseAsset> asset(Release release, String name) {
    return database
        .find(ReleaseAsset.class)
        .where()
        .eq("release", release)
        .eq("name", name)
        .findOneOrEmpty();
  }

  Optional<ReleaseAsset> download(long id, String token) {
    return database
        .find(ReleaseAsset.class)
        .where()
        .idEq(id)
        .eq("downloadToken", token)
        .findOneOrEmpty();
  }

  /** Counts a download with an update statement, so that downloads never conflict. */
  void downloaded(ReleaseAsset asset) {
    database
        .update(ReleaseAsset.class)
        .setRaw("download_count = download_count + 1")
        .where()
        .idEq(asset.getId())
        .update();
  }

  void save(Object entity) {
    database.save(entity);
  }

  void delete(Object entity) {
    database.delete(entity);
  }

  private ExpressionList<Release> visible(Repo repo, boolean drafts) {
    ExpressionList<Release> where = database.find(Release.class).where().eq("repository", repo);
    if (!drafts) {
      where.eq("draft", false);
    }
    return where;
  }
}
