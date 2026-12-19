package eu.vnagy.hubstitute.core.contents;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.gitdata.GitData;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheBuilder;
import org.eclipse.jgit.dircache.DirCacheEditor;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.errors.ConfigInvalidException;
import org.eclipse.jgit.lib.BlobBasedConfig;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Config;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevTree;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * The Contents API: files and directories at a ref, and commits that change one file. Changes are
 * commits on a branch, made with a compare-and-swap of the branch, so they and pushes over git
 * can't overwrite each other (DESIGN.md §6, §7).
 */
@Service
public class Contents {

  private final GitStorage storage;

  public Contents(GitStorage storage) {
    this.storage = storage;
  }

  /** What a path is at a ref. */
  public sealed interface Content permits File, Directory, Symlink, Submodule {
    String path();

    String sha();
  }

  public record File(String path, String sha, byte[] content) implements Content {}

  /**
   * @param size a blob's size, 0 for the others (as GitHub)
   */
  public record Entry(String path, String type, String sha, long size) {}

  public record Directory(String path, String sha, List<Entry> entries) implements Content {}

  public record Symlink(String path, String sha, String target) implements Content {}

  public record Submodule(String path, String sha, String url) implements Content {}

  /**
   * What a path is at a ref.
   *
   * @param ref a branch, tag or commit SHA; the default branch if {@code null}
   */
  public Content get(long repositoryId, String path, String ref) {
    return storage.with(
        repositoryId,
        repository -> {
          RevCommit commit = commit(repository, ref);
          RevTree tree = commit.getTree();
          if (path.isEmpty()) {
            return directory(repository, "", tree);
          }
          try (TreeWalk walk = TreeWalk.forPath(repository, path, tree)) {
            if (walk == null) {
              throw notFound();
            }
            FileMode mode = walk.getFileMode(0);
            ObjectId id = walk.getObjectId(0);
            if (mode == FileMode.TREE) {
              return directory(repository, path, id);
            }
            if (mode == FileMode.GITLINK) {
              return new Submodule(
                  path,
                  id.name(),
                  submoduleUrl(repository, tree, path).orElseThrow(Contents::notFound));
            }
            byte[] content = repository.open(id, Constants.OBJ_BLOB).getBytes();
            if (mode == FileMode.SYMLINK) {
              String target = new String(content, StandardCharsets.UTF_8);
              return symlinkTarget(repository, tree, path, target)
                  .orElseGet(() -> new Symlink(path, id.name(), target));
            }
            return new File(path, id.name(), content);
          }
        });
  }

  private static RevCommit commit(Repository repository, String ref) throws IOException {
    if (ref == null && repository.exactRef(Constants.HEAD).getObjectId() == null) {
      throw new ApiException(HttpStatus.NOT_FOUND, "This repository is empty.");
    }
    String revision = ref == null ? Constants.HEAD : ref;
    ObjectId id =
        GitData.resolve(repository, revision + "^{commit}")
            .orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "No commit found for the ref " + revision));
    try (RevWalk walk = new RevWalk(repository)) {
      return walk.parseCommit(id);
    }
  }

  private static Directory directory(Repository repository, String path, ObjectId tree)
      throws IOException {
    List<Entry> entries = new ArrayList<>();
    try (TreeWalk walk = new TreeWalk(repository)) {
      walk.addTree(tree);
      while (walk.next()) {
        FileMode mode = walk.getFileMode(0);
        ObjectId id = walk.getObjectId(0);
        String type;
        long size = 0;
        if (mode == FileMode.TREE) {
          type = "dir";
        } else if (mode == FileMode.GITLINK) {
          type = "submodule";
        } else {
          type = mode == FileMode.SYMLINK ? "symlink" : "file";
          size = walk.getObjectReader().getObjectSize(id, Constants.OBJ_BLOB);
        }
        String name = walk.getPathString();
        entries.add(new Entry(path.isEmpty() ? name : path + "/" + name, type, id.name(), size));
      }
    }
    return new Directory(path, tree.name(), entries);
  }

  /**
   * As GitHub's documentation says: a symlink to a file in the repository is answered with that
   * file. Anything else (a directory, outside the repository, nothing) with the symlink itself.
   */
  private static Optional<Content> symlinkTarget(
      Repository repository, RevTree tree, String path, String target) throws IOException {
    int slash = path.lastIndexOf('/');
    Optional<String> resolved =
        normalized((slash < 0 ? "" : path.substring(0, slash + 1)) + target);
    if (target.startsWith("/") || resolved.isEmpty()) {
      return Optional.empty();
    }
    try (TreeWalk walk = TreeWalk.forPath(repository, resolved.get(), tree)) {
      if (walk == null
          || walk.getFileMode(0).getObjectType() != Constants.OBJ_BLOB
          || walk.getFileMode(0) == FileMode.SYMLINK) {
        return Optional.empty();
      }
      ObjectId id = walk.getObjectId(0);
      return Optional.of(
          new File(resolved.get(), id.name(), repository.open(id, Constants.OBJ_BLOB).getBytes()));
    }
  }

  /** {@code a/./b/../c} is {@code a/c}; empty if it leaves the repository. */
  private static Optional<String> normalized(String path) {
    Deque<String> parts = new ArrayDeque<>();
    for (String part : path.split("/")) {
      if (part.equals("..")) {
        if (parts.isEmpty()) {
          return Optional.empty();
        }
        parts.removeLast();
      } else if (!part.isEmpty() && !part.equals(".")) {
        parts.addLast(part);
      }
    }
    return Optional.of(String.join("/", parts));
  }

  /** The URL {@code .gitmodules} gives the submodule at {@code path}. */
  private static Optional<String> submoduleUrl(Repository repository, RevTree tree, String path)
      throws IOException {
    try (TreeWalk walk = TreeWalk.forPath(repository, Constants.DOT_GIT_MODULES, tree)) {
      if (walk == null) {
        return Optional.empty();
      }
      Config config =
          new BlobBasedConfig(
              null, repository.open(walk.getObjectId(0), Constants.OBJ_BLOB).getBytes());
      for (String name : config.getSubsections("submodule")) {
        if (path.equals(config.getString("submodule", name, "path"))) {
          return Optional.ofNullable(config.getString("submodule", name, "url"));
        }
      }
      return Optional.empty();
    } catch (ConfigInvalidException e) {
      return Optional.empty();
    }
  }

  /**
   * A change of one file.
   *
   * @param content the new content, or {@code null} to delete the file
   * @param sha the blob SHA the file has now, or {@code null} for a new file
   * @param branch the default branch if {@code null}
   */
  public record Change(
      String path,
      byte[] content,
      String sha,
      String branch,
      String message,
      GitStorage.Person author,
      GitStorage.Person committer) {}

  /**
   * A change's commit.
   *
   * @param file the file afterwards, or {@code null} if it was deleted
   * @param created whether the file is new
   */
  public record Changed(GitStorage.Commit commit, String branch, File file, boolean created) {}

  /**
   * Commits a change of one file onto a branch. In an empty repository this creates the branch,
   * which becomes the default branch, as on GitHub.
   */
  public Changed change(long repositoryId, Change change) {
    String path = change.path();
    if (path.isEmpty() || !GitData.validPath(path)) {
      throw ApiException.validationFailed(FieldError.invalid("Content", "path"));
    }
    return storage.with(
        repositoryId,
        repository -> {
          String branch =
              change.branch() != null ? change.branch() : GitStorage.defaultBranch(repository);
          String refName = Constants.R_HEADS + branch;
          Ref ref = repository.exactRef(refName);
          if (ref == null && !GitStorage.isEmpty(repository)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Branch " + branch + " not found");
          }
          try (RevWalk walk = new RevWalk(repository);
              ObjectInserter inserter = repository.newObjectInserter()) {
            RevCommit parent = ref == null ? null : walk.parseCommit(ref.getObjectId());
            DirCache index = DirCache.newInCore();
            DirCacheBuilder builder = index.builder();
            if (parent != null) {
              builder.addTree(
                  new byte[0], DirCacheEntry.STAGE_0, walk.getObjectReader(), parent.getTree());
            }
            builder.finish();
            DirCacheEntry existing = index.getEntry(path);

            DirCacheEditor editor = index.editor();
            ObjectId blob = null;
            if (change.content() == null) {
              if (existing == null) {
                throw notFound();
              }
              requireSha(existing, change.sha(), path);
              editor.add(new DirCacheEditor.DeletePath(path));
            } else {
              if (existing == null && (isDirectory(index, path) || hasFileAbove(index, path))) {
                throw ApiException.validationFailed(FieldError.invalid("Content", "path"));
              }
              if (existing != null && change.sha() == null) {
                throw ApiException.unprocessable("Invalid request.\n\n\"sha\" wasn't supplied.");
              }
              if (existing != null || change.sha() != null) {
                requireSha(existing, change.sha(), path);
              }
              blob = inserter.insert(Constants.OBJ_BLOB, change.content());
              FileMode mode = existing == null ? FileMode.REGULAR_FILE : existing.getFileMode();
              ObjectId id = blob;
              editor.add(
                  new DirCacheEditor.PathEdit(path) {
                    @Override
                    public void apply(DirCacheEntry entry) {
                      entry.setFileMode(mode);
                      entry.setObjectId(id);
                    }
                  });
            }
            editor.finish();

            CommitBuilder commit = new CommitBuilder();
            commit.setTreeId(index.writeTree(inserter));
            if (parent != null) {
              commit.setParentId(parent);
            }
            commit.setAuthor(GitStorage.ident(change.author()));
            commit.setCommitter(GitStorage.ident(change.committer()));
            commit.setMessage(change.message());
            ObjectId commitId = inserter.insert(commit);
            inserter.flush();

            RefUpdate update = repository.updateRef(refName);
            update.setExpectedOldObjectId(parent == null ? ObjectId.zeroId() : parent);
            update.setNewObjectId(commitId);
            RefUpdate.Result result = update.update();
            if (result != RefUpdate.Result.NEW && result != RefUpdate.Result.FAST_FORWARD) {
              // Someone else moved the branch since it was read.
              throw ApiException.conflict("Branch " + branch + " was changed at the same time");
            }
            GitStorage.adoptAsDefaultBranch(repository, refName);
            return new Changed(
                GitStorage.commit(walk.parseCommit(commitId)),
                branch,
                blob == null ? null : new File(path, blob.name(), change.content()),
                existing == null);
          }
        });
  }

  /** The file's current blob must be the one the request names, as on GitHub. */
  private static void requireSha(DirCacheEntry existing, String sha, String path) {
    if (existing == null || !existing.getObjectId().name().equals(sha)) {
      throw ApiException.conflict(path + " does not match " + sha);
    }
  }

  private static boolean isDirectory(DirCache index, String path) {
    return index.getEntriesWithin(path).length > 0;
  }

  private static boolean hasFileAbove(DirCache index, String path) {
    for (int slash = path.indexOf('/'); slash > 0; slash = path.indexOf('/', slash + 1)) {
      if (index.getEntry(path.substring(0, slash)) != null) {
        return true;
      }
    }
    return false;
  }

  private static ApiException notFound() {
    return GitData.notFound();
  }
}
