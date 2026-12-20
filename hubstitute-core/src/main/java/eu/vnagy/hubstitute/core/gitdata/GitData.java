package eu.vnagy.hubstitute.core.gitdata;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.git.GitStorage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheBuilder;
import org.eclipse.jgit.dircache.DirCacheEditor;
import org.eclipse.jgit.dircache.DirCacheEditor.DeletePath;
import org.eclipse.jgit.dircache.DirCacheEditor.DeleteTree;
import org.eclipse.jgit.dircache.DirCacheEditor.PathEdit;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.errors.AmbiguousObjectException;
import org.eclipse.jgit.errors.IncorrectObjectTypeException;
import org.eclipse.jgit.errors.RevisionSyntaxException;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.GpgSignature;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevObject;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * The Git Data API: blobs, trees, commits and refs, read from and written to the bare repositories
 * (DESIGN.md §6, §7). Objects are only ever added; refs change by compare-and-swap, so a ref that
 * moved since it was read isn't overwritten.
 *
 * <p>The errors are GitHub's where its documentation names them ({@code Reference already exists},
 * {@code Update is not a fast forward}, {@code Git Repository is empty.}); the others are ours.
 */
@Service
public class GitData {

  public static final String EMPTY_REPOSITORY = "Git Repository is empty.";

  private final GitStorage storage;

  public GitData(GitStorage storage) {
    this.storage = storage;
  }

  public record Blob(String sha, byte[] content) {}

  /**
   * An entry of a tree.
   *
   * @param mode e.g. {@code 100644} or {@code 040000}
   * @param type {@code blob}, {@code tree} or {@code commit} (a submodule)
   * @param size a blob's size; {@code null} for the others
   */
  public record TreeEntry(String path, String mode, String type, String sha, Long size) {}

  public record Tree(String sha, List<TreeEntry> entries) {}

  /**
   * A ref.
   *
   * @param name the full name, {@code refs/heads/main}
   * @param type the type of the object it points at: {@code commit}, {@code tag}, …
   */
  public record Ref(String name, String type, String sha) {}

  /**
   * An entry of a create-tree request: {@code sha} or {@code content}, or neither to delete the
   * path.
   */
  public record TreeEdit(String path, FileMode mode, String sha, String content) {

    boolean deletes() {
      return sha == null && content == null;
    }
  }

  public record NewCommit(
      String message,
      String tree,
      List<String> parents,
      GitStorage.Person author,
      GitStorage.Person committer,
      String signature) {}

  @FunctionalInterface
  private interface Writing<T> {
    T run(Repository repository, ObjectInserter inserter) throws IOException;
  }

  // Blobs

  public String createBlob(long repositoryId, byte[] content) {
    return write(
        repositoryId,
        (repository, inserter) -> inserter.insert(Constants.OBJ_BLOB, content).name());
  }

  public Optional<Blob> blob(long repositoryId, String sha) {
    return storage.with(
        repositoryId,
        repository -> {
          Optional<ObjectId> id = existing(repository, sha, Constants.OBJ_BLOB);
          return id.isEmpty()
              ? Optional.empty()
              : Optional.of(new Blob(id.get().name(), repository.open(id.get()).getBytes()));
        });
  }

  // Trees

  /**
   * A tree, by SHA, or the tree of a commit, branch or tag.
   *
   * @param recursive whether to list the subtrees' entries too, each after its subtree
   */
  public Optional<Tree> tree(long repositoryId, String treeish, boolean recursive) {
    return storage.with(
        repositoryId,
        repository -> {
          Optional<ObjectId> tree = resolve(repository, treeish + "^{tree}");
          return tree.isEmpty()
              ? Optional.empty()
              : Optional.of(listTree(repository, tree.get(), recursive));
        });
  }

  /**
   * GitHub's create-tree: the entries of {@code baseTree} (if given), with {@code edits} applied.
   * An edit's path may be nested ({@code a/b/c.txt}); a tree entry replaces the whole directory.
   * Deleting a path that doesn't exist is an error, as GitHub's documentation says.
   */
  public Tree createTree(long repositoryId, String baseTree, List<TreeEdit> edits) {
    return write(
        repositoryId,
        (repository, inserter) -> {
          DirCache index = DirCache.newInCore();
          try (ObjectReader reader = repository.newObjectReader()) {
            DirCacheBuilder builder = index.builder();
            if (baseTree != null) {
              ObjectId base =
                  existing(repository, baseTree, Constants.OBJ_TREE)
                      .orElseThrow(() ->
                          ApiException.validationFailed(FieldError.invalid("Tree", "base_tree")));
              builder.addTree(new byte[0], DirCacheEntry.STAGE_0, reader, base);
            }
            builder.finish();

            DirCacheEditor removals = index.editor();
            for (TreeEdit edit : edits) {
              if (edit.deletes() || edit.mode() == FileMode.TREE) {
                boolean file = index.getEntry(edit.path()) != null;
                if (edit.deletes() && !file && index.getEntriesWithin(edit.path()).length == 0) {
                  throw ApiException.unprocessable(
                      "tree.path " + edit.path() + " doesn't exist, so it can't be deleted");
                }
                removals.add(file ? new DeletePath(edit.path()) : new DeleteTree(edit.path()));
              }
            }
            removals.finish();

            DirCacheEditor additions = index.editor();
            for (TreeEdit edit : edits) {
              if (edit.deletes()) {
                continue;
              }
              if (edit.mode() == FileMode.TREE) {
                ObjectId subtree = requireExisting(repository, edit, Constants.OBJ_TREE);
                try (TreeWalk walk = new TreeWalk(reader)) {
                  walk.addTree(subtree);
                  walk.setRecursive(true);
                  while (walk.next()) {
                    put(
                        additions,
                        edit.path() + "/" + walk.getPathString(),
                        walk.getFileMode(0),
                        walk.getObjectId(0));
                  }
                }
              } else {
                ObjectId id;
                if (edit.content() != null) {
                  id =
                      inserter.insert(
                          Constants.OBJ_BLOB, edit.content().getBytes(StandardCharsets.UTF_8));
                } else if (edit.mode() == FileMode.GITLINK) {
                  // A submodule's commit lives in another repository.
                  id = ObjectId.fromString(edit.sha());
                } else {
                  id = requireExisting(repository, edit, Constants.OBJ_BLOB);
                }
                put(additions, edit.path(), edit.mode(), id);
              }
            }
            additions.finish();
            ObjectId tree = index.writeTree(inserter);
            inserter.flush();
            return listTree(repository, tree, false);
          }
        });
  }

  private static ObjectId requireExisting(Repository repository, TreeEdit edit, int type)
      throws IOException {
    return existing(repository, edit.sha(), type)
        .orElseThrow(() ->
            ApiException.unprocessable(
                "tree.sha " + edit.sha() + " is not a valid " + Constants.typeString(type)));
  }

  private static void put(DirCacheEditor editor, String path, FileMode mode, ObjectId id) {
    editor.add(
        new PathEdit(path) {
          @Override
          public void apply(DirCacheEntry entry) {
            entry.setFileMode(mode);
            entry.setObjectId(id);
          }
        });
  }

  private static Tree listTree(Repository repository, ObjectId tree, boolean recursive)
      throws IOException {
    List<TreeEntry> entries = new ArrayList<>();
    try (TreeWalk walk = new TreeWalk(repository)) {
      walk.addTree(tree);
      while (walk.next()) {
        FileMode mode = walk.getFileMode(0);
        ObjectId id = walk.getObjectId(0);
        Long size =
            mode.getObjectType() == Constants.OBJ_BLOB
                ? walk.getObjectReader().getObjectSize(id, Constants.OBJ_BLOB)
                : null;
        entries.add(
            new TreeEntry(
                walk.getPathString(),
                mode(mode),
                Constants.typeString(mode.getObjectType()),
                id.name(),
                size));
        if (recursive && walk.isSubtree()) {
          walk.enterSubtree();
        }
      }
    }
    return new Tree(tree.name(), entries);
  }

  /** A mode as GitHub writes it: six octal digits, {@code 040000} for a tree. */
  public static String mode(FileMode mode) {
    return "%06o".formatted(mode.getBits());
  }

  // Commits

  public GitStorage.Commit createCommit(long repositoryId, NewCommit commit) {
    return write(
        repositoryId,
        (repository, inserter) -> {
          ObjectId tree =
              existing(repository, commit.tree(), Constants.OBJ_TREE)
                  .orElseThrow(() -> ApiException.unprocessable("Tree SHA does not exist"));
          List<ObjectId> parents = new ArrayList<>();
          for (String parent : commit.parents()) {
            parents.add(
                existing(repository, parent, Constants.OBJ_COMMIT)
                    .orElseThrow(() ->
                        ApiException.unprocessable(
                            "Parent SHA does not exist or is not a commit object")));
          }
          CommitBuilder builder = new CommitBuilder();
          builder.setTreeId(tree);
          builder.setParentIds(parents);
          builder.setAuthor(GitStorage.ident(commit.author()));
          builder.setCommitter(GitStorage.ident(commit.committer()));
          builder.setMessage(commit.message());
          if (commit.signature() != null) {
            builder.setGpgSignature(
                new GpgSignature(commit.signature().getBytes(StandardCharsets.UTF_8)));
          }
          ObjectId id = inserter.insert(builder);
          inserter.flush();
          try (RevWalk walk = new RevWalk(repository)) {
            return GitStorage.commit(walk.parseCommit(id));
          }
        });
  }

  public Optional<GitStorage.Commit> commit(long repositoryId, String sha) {
    return storage.with(
        repositoryId,
        repository -> {
          Optional<ObjectId> id = existing(repository, sha, Constants.OBJ_COMMIT);
          if (id.isEmpty()) {
            return Optional.empty();
          }
          try (RevWalk walk = new RevWalk(repository)) {
            return Optional.of(GitStorage.commit(walk.parseCommit(id.get())));
          }
        });
  }

  // Refs

  /** The refs whose names start with {@code prefix} (a plain string prefix), by name. */
  public List<Ref> refs(long repositoryId, String prefix) {
    return storage.with(
        repositoryId,
        repository -> {
          requireNotEmpty(repository);
          List<Ref> refs = new ArrayList<>();
          // Under refs/, refs are never symbolic: HEAD is the only symbolic ref there is, and
          // pushes can't create any.
          for (org.eclipse.jgit.lib.Ref ref : repository.getRefDatabase().getRefsByPrefix(prefix)) {
            refs.add(ref(repository, ref.getName(), ref.getObjectId()));
          }
          refs.sort(Comparator.comparing(Ref::name));
          return refs;
        });
  }

  public Optional<Ref> ref(long repositoryId, String name) {
    return storage.with(
        repositoryId,
        repository -> {
          requireNotEmpty(repository);
          org.eclipse.jgit.lib.Ref ref = repository.exactRef(name);
          return ref == null
              ? Optional.empty()
              : Optional.of(ref(repository, name, ref.getObjectId()));
        });
  }

  /**
   * GitHub's rule: a ref name starts with {@code refs} and has at least two slashes ({@code
   * refs/heads/main}). It must also be a valid git ref name.
   */
  public Ref createRef(long repositoryId, String name, String sha) {
    if (!name.startsWith(Constants.R_REFS)
        || name.chars().filter(c -> c == '/').count() < 2
        || !Repository.isValidRefName(name)) {
      throw ApiException.unprocessable("Reference name is not valid: " + name);
    }
    return storage.with(
        repositoryId,
        repository -> {
          requireNotEmpty(repository);
          ObjectId id = requireObject(repository, sha);
          if (repository.exactRef(name) != null) {
            throw ApiException.unprocessable("Reference already exists");
          }
          RefUpdate update = repository.updateRef(name);
          update.setExpectedOldObjectId(ObjectId.zeroId());
          update.setNewObjectId(id);
          requireUpdated(update.update());
          GitStorage.adoptAsDefaultBranch(repository, name);
          return ref(repository, name, id);
        });
  }

  /** Moves a ref: only forwards unless {@code force}, and only from where it was read. */
  public Ref updateRef(long repositoryId, String name, String sha, boolean force) {
    return storage.with(
        repositoryId,
        repository -> {
          requireNotEmpty(repository);
          ObjectId current = requireRef(repository, name);
          ObjectId id = requireObject(repository, sha);
          if (!force && !isFastForward(repository, current, id)) {
            throw ApiException.unprocessable("Update is not a fast forward");
          }
          RefUpdate update = repository.updateRef(name);
          update.setExpectedOldObjectId(current);
          update.setNewObjectId(id);
          update.setForceUpdate(true);
          requireUpdated(update.update());
          return ref(repository, name, id);
        });
  }

  public void deleteRef(long repositoryId, String name) {
    storage.with(
        repositoryId,
        repository -> {
          requireNotEmpty(repository);
          ObjectId current = requireRef(repository, name);
          RefUpdate update = repository.updateRef(name);
          update.setExpectedOldObjectId(current);
          update.setForceUpdate(true);
          requireUpdated(update.delete());
          return null;
        });
  }

  /** A ref changed by someone else between reading and writing it isn't overwritten. */
  private static void requireUpdated(RefUpdate.Result result) {
    switch (result) {
      case NEW, FAST_FORWARD, FORCED, NO_CHANGE -> {}
      default -> throw ApiException.conflict("Reference update failed: " + result);
    }
  }

  private static ObjectId requireRef(Repository repository, String name) throws IOException {
    org.eclipse.jgit.lib.Ref ref = repository.exactRef(name);
    if (ref == null) {
      throw ApiException.unprocessable("Reference does not exist");
    }
    return ref.getObjectId();
  }

  private static ObjectId requireObject(Repository repository, String sha) throws IOException {
    if (!ObjectId.isId(sha)) {
      throw ApiException.unprocessable("Object does not exist");
    }
    ObjectId id = ObjectId.fromString(sha);
    if (!repository.getObjectDatabase().has(id)) {
      throw ApiException.unprocessable("Object does not exist");
    }
    return id;
  }

  private static boolean isFastForward(Repository repository, ObjectId from, ObjectId to)
      throws IOException {
    try (RevWalk walk = new RevWalk(repository)) {
      RevObject old = walk.parseAny(from);
      RevObject target = walk.parseAny(to);
      return old instanceof RevCommit oldCommit
          && target instanceof RevCommit newCommit
          && walk.isMergedInto(oldCommit, newCommit);
    }
  }

  private static Ref ref(Repository repository, String name, ObjectId id) throws IOException {
    return new Ref(name, Constants.typeString(repository.open(id).getType()), id.name());
  }

  /** The Git Data API's refs don't work in a repository without branches (GitHub's {@code 409}). */
  private static void requireNotEmpty(Repository repository) throws IOException {
    if (GitStorage.isEmpty(repository)) {
      throw ApiException.conflict(EMPTY_REPOSITORY);
    }
  }

  // Shared

  /** The object, if {@code sha} is a full SHA of an object of that type. */
  public static Optional<ObjectId> existing(Repository repository, String sha, int type)
      throws IOException {
    if (sha == null || !ObjectId.isId(sha)) {
      return Optional.empty();
    }
    ObjectId id = ObjectId.fromString(sha);
    return repository.getObjectDatabase().has(id) && repository.open(id).getType() == type
        ? Optional.of(id)
        : Optional.empty();
  }

  /**
   * What a revision names: a SHA, a branch or a tag, optionally with a suffix such as {@code
   * ^{commit}}. Empty if it names nothing (or nothing of that type).
   */
  public static Optional<ObjectId> resolve(Repository repository, String revision)
      throws IOException {
    try {
      return Optional.ofNullable(repository.resolve(revision));
    } catch (RevisionSyntaxException
        | AmbiguousObjectException
        | IncorrectObjectTypeException
        | org.eclipse.jgit.errors.MissingObjectException e) {
      // A full SHA parses without its object; peeling it (^{commit}) then finds it missing.
      return Optional.empty();
    }
  }

  private <T> T write(long repositoryId, Writing<T> writing) {
    return storage.with(
        repositoryId,
        repository -> {
          try (ObjectInserter inserter = repository.newObjectInserter()) {
            T result = writing.run(repository, inserter);
            inserter.flush();
            return result;
          }
        });
  }

  public static ApiException notFound() {
    return new ApiException(HttpStatus.NOT_FOUND, "Not Found");
  }

  /** A path git accepts in a tree: no empty, {@code .}, {@code ..} or {@code .git} parts. */
  public static boolean validPath(String path) {
    try {
      new DirCacheEntry(path);
      return true;
    } catch (IllegalArgumentException e) {
      return false;
    }
  }
}
