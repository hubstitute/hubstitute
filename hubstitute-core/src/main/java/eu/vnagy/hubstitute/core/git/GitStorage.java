package eu.vnagy.hubstitute.core.git;

import eu.vnagy.hubstitute.core.config.HubstituteProperties;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.TreeFormatter;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.util.FileUtils;
import org.springframework.stereotype.Component;

/**
 * The bare git repositories, one per repository, at {@code
 * {data-dir}/repositories/{repositoryId}.git} (DESIGN.md §6). Keyed by ID, so that renames don't
 * move directories.
 *
 * <p>Refs live only here: branches, tags and the default branch ({@code HEAD}) are always read from
 * git, never from the database.
 *
 * <p>Git failing is an {@link UncheckedIOException}: a server error, and it rolls the surrounding
 * transaction back.
 */
@Component
public class GitStorage {

  private static final Pattern DIRECTORY = Pattern.compile("(\\d{1,18})\\.git");

  private final Path root;

  public GitStorage(HubstituteProperties properties) {
    this.root = properties.dataDir().resolve("repositories").toAbsolutePath();
    io(() -> Files.createDirectories(root));
  }

  public record Branch(String name, String sha) {}

  /** A tag, with the commit it points at (annotated tags are peeled). */
  public record Tag(String name, String sha) {}

  public record Person(String name, String email, Instant when) {}

  /**
   * A commit.
   *
   * @param signature its {@code gpgsig}, or {@code null}
   */
  public record Commit(
      String sha,
      String treeSha,
      List<String> parents,
      Person author,
      Person committer,
      String message,
      String signature) {}

  /** What a new repository's first commit says. */
  public record InitialCommit(String path, String content, String message, Person author) {}

  /** Something git does that may fail with an {@link IOException}. */
  @FunctionalInterface
  public interface IoAction<T> {
    T run() throws IOException;
  }

  /** Runs {@code action}; git failing is an {@link UncheckedIOException}. */
  public static <T> T io(IoAction<T> action) {
    try {
      return action.run();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Something done with an open repository. */
  @FunctionalInterface
  public interface RepositoryAction<T> {
    T run(Repository repository) throws IOException;
  }

  /** Runs {@code action} on the opened repository, and closes it. */
  public <T> T with(long repositoryId, RepositoryAction<T> action) {
    return io(() -> {
      try (Repository repository = open(repositoryId)) {
        return action.run(repository);
      }
    });
  }

  public Path directory(long repositoryId) {
    return root.resolve(repositoryId + ".git");
  }

  /**
   * A new, empty bare repository whose {@code HEAD} names {@code defaultBranch}. Fails if the
   * directory exists already.
   */
  public void create(long repositoryId, String defaultBranch) {
    io(() -> {
      try (Repository repository =
          new FileRepositoryBuilder()
              .setGitDir(directory(repositoryId).toFile())
              .setBare()
              .build()) {
        repository.create(true);
        setDefaultBranch(repository, defaultBranch);
      }
      return null;
    });
  }

  /** Commits one file onto the default branch of an empty repository. */
  public void commitInitialFile(long repositoryId, InitialCommit initial) {
    io(() -> {
      try (Repository repository = open(repositoryId);
          ObjectInserter inserter = repository.newObjectInserter()) {
        ObjectId blob =
            inserter.insert(Constants.OBJ_BLOB, initial.content().getBytes(StandardCharsets.UTF_8));
        TreeFormatter tree = new TreeFormatter();
        tree.append(initial.path(), FileMode.REGULAR_FILE, blob);
        ObjectId treeId = inserter.insert(tree);
        PersonIdent author = ident(initial.author());
        CommitBuilder commit = new CommitBuilder();
        commit.setTreeId(treeId);
        commit.setAuthor(author);
        commit.setCommitter(author);
        commit.setMessage(initial.message());
        ObjectId commitId = inserter.insert(commit);
        inserter.flush();

        RefUpdate update = repository.updateRef(Constants.HEAD);
        update.setNewObjectId(commitId);
        update.setExpectedOldObjectId(ObjectId.zeroId());
        update.setRefLogIdent(author);
        update.setRefLogMessage("commit (initial): " + initial.message(), false);
        return update.update();
      }
    });
  }

  /** Deletes the repository's directory, if it's there. */
  public void delete(long repositoryId) {
    io(() -> {
      FileUtils.delete(
          directory(repositoryId).toFile(),
          FileUtils.RECURSIVE | FileUtils.RETRY | FileUtils.SKIP_MISSING);
      return null;
    });
  }

  /**
   * Deletes the directories of repositories that don't exist (any more): left over when deleting a
   * directory failed after its row was gone, or when the process stopped half-way through creating
   * one. Returns the IDs of the deleted ones.
   *
   * @param existing which of the given IDs have a repository
   */
  public List<Long> sweep(Function<Set<Long>, Set<Long>> existing) {
    List<Long> ids = new ArrayList<>();
    io(() -> {
      try (Stream<Path> children = Files.list(root)) {
        children.forEach(child -> {
          Matcher matcher = DIRECTORY.matcher(child.getFileName().toString());
          if (matcher.matches() && Files.isDirectory(child)) {
            ids.add(Long.parseLong(matcher.group(1)));
          }
        });
      }
      return null;
    });
    Set<Long> keep = existing.apply(Set.copyOf(ids));
    List<Long> orphans = ids.stream().filter(id -> !keep.contains(id)).sorted().toList();
    orphans.forEach(this::delete);
    return orphans;
  }

  /** Opens a repository; the caller closes it. */
  public Repository open(long repositoryId) throws IOException {
    return new FileRepositoryBuilder()
        .setGitDir(directory(repositoryId).toFile())
        .setMustExist(true)
        .build();
  }

  /** The branch {@code HEAD} names, whether or not it exists yet. */
  public String defaultBranch(long repositoryId) {
    return with(repositoryId, GitStorage::defaultBranch);
  }

  public static String defaultBranch(Repository repository) throws IOException {
    return Repository.shortenRefName(repository.exactRef(Constants.HEAD).getTarget().getName());
  }

  /** Whether the repository has no branches: GitHub calls such a repository empty. */
  public static boolean isEmpty(Repository repository) throws IOException {
    return repository.getRefDatabase().getRefsByPrefix(Constants.R_HEADS).isEmpty();
  }

  /** Points {@code HEAD} at another branch. Doesn't check that the branch exists. */
  public void setDefaultBranch(long repositoryId, String branch) {
    io(() -> {
      try (Repository repository = open(repositoryId)) {
        return setDefaultBranch(repository, branch);
      }
    });
  }

  static RefUpdate.Result setDefaultBranch(Repository repository, String branch)
      throws IOException {
    return repository.updateRef(Constants.HEAD).link(Constants.R_HEADS + branch);
  }

  /**
   * After {@code ref} was created: if it's a branch and the default branch doesn't exist, {@code
   * ref} becomes the default branch. GitHub does the same for the first branch of an empty
   * repository.
   */
  public static void adoptAsDefaultBranch(Repository repository, String ref) throws IOException {
    if (ref.startsWith(Constants.R_HEADS)
        && repository.exactRef(Constants.HEAD).getObjectId() == null) {
      setDefaultBranch(repository, ref.substring(Constants.R_HEADS.length()));
    }
  }

  /** All branches, by name. */
  public List<Branch> branches(long repositoryId) {
    return io(() -> {
      try (Repository repository = open(repositoryId)) {
        return repository.getRefDatabase().getRefsByPrefix(Constants.R_HEADS).stream()
            .map(ref ->
                new Branch(
                    ref.getName().substring(Constants.R_HEADS.length()), ref.getObjectId().name()))
            .sorted(Comparator.comparing(Branch::name))
            .toList();
      }
    });
  }

  public Optional<Branch> branch(long repositoryId, String name) {
    return io(() -> {
      try (Repository repository = open(repositoryId)) {
        return Optional.ofNullable(repository.exactRef(Constants.R_HEADS + name))
            .map(ref -> new Branch(name, ref.getObjectId().name()));
      }
    });
  }

  /** All tags, by name, each with the commit it points at. */
  public List<Tag> tags(long repositoryId) {
    return io(() -> {
      try (Repository repository = open(repositoryId)) {
        List<Tag> tags = new ArrayList<>();
        for (Ref ref : repository.getRefDatabase().getRefsByPrefix(Constants.R_TAGS)) {
          Ref peeled = repository.getRefDatabase().peel(ref);
          ObjectId target =
              peeled.getPeeledObjectId() != null ? peeled.getPeeledObjectId() : ref.getObjectId();
          tags.add(new Tag(ref.getName().substring(Constants.R_TAGS.length()), target.name()));
        }
        tags.sort(Comparator.comparing(Tag::name));
        return tags;
      }
    });
  }

  public Commit commit(long repositoryId, String sha) {
    return io(() -> {
      try (Repository repository = open(repositoryId);
          RevWalk walk = new RevWalk(repository)) {
        return commit(walk.parseCommit(ObjectId.fromString(sha)));
      }
    });
  }

  /** A parsed commit, as a {@link Commit}. */
  public static Commit commit(RevCommit commit) {
    List<String> parents = new ArrayList<>();
    for (RevCommit parent : commit.getParents()) {
      parents.add(parent.name());
    }
    byte[] signature = commit.getRawGpgSignature();
    return new Commit(
        commit.name(),
        commit.getTree().name(),
        List.copyOf(parents),
        person(commit.getAuthorIdent()),
        person(commit.getCommitterIdent()),
        commit.getFullMessage(),
        signature == null ? null : new String(signature, StandardCharsets.UTF_8));
  }

  private static Person person(PersonIdent ident) {
    return new Person(ident.getName(), ident.getEmailAddress(), ident.getWhenAsInstant());
  }

  /** A git identity, in UTC. */
  public static PersonIdent ident(Person person) {
    return new PersonIdent(person.name(), person.email(), person.when(), ZoneOffset.UTC);
  }
}
