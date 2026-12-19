package eu.vnagy.hubstitute.server.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.stream.StreamSupport;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;

/**
 * A local working copy, driven with JGit as a git client would: commits, branches, tags, push and
 * clone over smart HTTP. Commits aren't signed, whatever the machine's git configuration says.
 */
public final class LocalGit implements AutoCloseable {

  public static final PersonIdent AUTHOR =
      new PersonIdent(
          "Alice", "alice@example.com", Instant.parse("2026-01-02T03:04:05Z"), ZoneOffset.UTC);

  private final Git git;
  private final Path directory;

  private LocalGit(Git git, Path directory) {
    this.git = git;
    this.directory = directory;
  }

  /** A new repository whose first branch is {@code main}. */
  public static LocalGit init() {
    Path directory = temporaryDirectory();
    try {
      return new LocalGit(
          Git.init().setDirectory(directory.toFile()).setInitialBranch("main").call(), directory);
    } catch (GitAPIException e) {
      throw new IllegalStateException(e);
    }
  }

  /** {@code git clone}; throws if git refuses. */
  public static LocalGit cloneFrom(String url, CredentialsProvider credentials)
      throws GitAPIException {
    Path directory = temporaryDirectory();
    Git git =
        Git.cloneRepository()
            .setURI(url)
            .setDirectory(directory.toFile())
            .setCredentialsProvider(credentials)
            .call();
    return new LocalGit(git, directory);
  }

  /** Credentials as git sends them to GitHub: a token as the password, any username. */
  public static CredentialsProvider token(String token) {
    return new UsernamePasswordCredentialsProvider("x-access-token", token);
  }

  public Git git() {
    return git;
  }

  public Path directory() {
    return directory;
  }

  /** Writes a file and commits it on the current branch. Returns the commit's SHA. */
  public String commit(String path, String content, String message) {
    try {
      Path file = directory.resolve(path);
      Files.createDirectories(file.getParent());
      Files.writeString(file, content, StandardCharsets.UTF_8);
      git.add().addFilepattern(path).call();
      RevCommit commit =
          git.commit()
              .setMessage(message)
              .setAuthor(AUTHOR)
              .setCommitter(AUTHOR)
              .setSign(false)
              .call();
      return commit.name();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (GitAPIException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Something done to the working copy before a commit. */
  @FunctionalInterface
  public interface Changes {
    void apply(Path directory) throws IOException;
  }

  /**
   * Applies {@code changes} to the working copy (new, changed, deleted or moved files) and commits
   * all of them. Returns the commit's SHA.
   */
  public String commitChanges(String message, Changes changes) {
    try {
      changes.apply(directory);
      git.add().addFilepattern(".").call();
      git.add().setUpdate(true).addFilepattern(".").call();
      return git.commit()
          .setMessage(message)
          .setAuthor(AUTHOR)
          .setCommitter(AUTHOR)
          .setSign(false)
          .call()
          .name();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (GitAPIException e) {
      throw new IllegalStateException(e);
    }
  }

  public void checkout(String branch) throws GitAPIException {
    git.checkout().setName(branch).call();
  }

  /** Creates a branch at the current commit and switches to it. */
  public void checkoutNewBranch(String name) throws GitAPIException {
    git.checkout().setCreateBranch(true).setName(name).call();
  }

  public void lightweightTag(String name) throws GitAPIException {
    git.tag().setName(name).setAnnotated(false).call();
  }

  public void annotatedTag(String name) throws GitAPIException {
    git.tag().setName(name).setMessage("Release " + name).setTagger(AUTHOR).setSigned(false).call();
  }

  /**
   * Pushes the given refspecs (e.g. {@code refs/heads/*:refs/heads/*}) and returns the status of
   * each ref update. Throws if the server refuses the whole push (authentication, access).
   */
  public List<RemoteRefUpdate.Status> push(
      String url, CredentialsProvider credentials, String... refSpecs) throws GitAPIException {
    Iterable<PushResult> results =
        git.push()
            .setRemote(url)
            .setCredentialsProvider(credentials)
            .setRefSpecs(Arrays.stream(refSpecs).map(RefSpec::new).toList())
            .call();
    return StreamSupport.stream(results.spliterator(), false)
        .flatMap(result -> result.getRemoteUpdates().stream())
        .map(RemoteRefUpdate::getStatus)
        .toList();
  }

  @Override
  public void close() {
    git.close();
  }

  private static Path temporaryDirectory() {
    try {
      return Files.createTempDirectory("hubstitute-local-git-");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
