package eu.vnagy.hubstitute.executor.act;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.RefSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Where actions hubstitute doesn't have come from (DESIGN.md §8): a git server, github.com by
 * default, as GitHub Enterprise Server gets actions from github.com through GitHub Connect.
 *
 * <p>Its repositories are fetched, anonymously, into a cache in the data directory, a bare
 * repository each, and checked out from there. A commit SHA there is used as it is; a branch or a
 * tag is fetched again once the repository's last fetch is older than the cache's time to live, so
 * a moved tag ({@code v4}) is picked up. Runs share the cache, one at a time per repository.
 */
final class FallbackActions {

  private static final Logger LOG = LoggerFactory.getLogger(FallbackActions.class);

  private static final Pattern SHA = Pattern.compile("^[0-9a-f]{40}$");

  private final String url;
  private final Path cache;
  private final Duration timeToLive;
  private final Map<String, Object> locks = new ConcurrentHashMap<>();
  private final Map<String, Instant> fetched = new ConcurrentHashMap<>();

  /**
   * @param url the server: repositories are {@code <url>/<owner>/<repo>.git}
   * @param cache where the fetched repositories are kept
   * @param timeToLive how long a fetch is good for branches and tags
   */
  FallbackActions(String url, Path cache, Duration timeToLive) {
    this.url = url.replaceAll("/+$", "");
    this.cache = cache;
    this.timeToLive = timeToLive;
  }

  /** The server, for messages. */
  String url() {
    return url;
  }

  /**
   * Checks the action's repository out at {@code ref} into {@code into}; false if neither the
   * server nor the cache has it.
   *
   * <p>A commit is fetched only if the cache hasn't it. Branches and tags are fetched once the
   * repository's last fetch (successful or not) is older than the time to live: a tag created since
   * is found only then, and a repository the server hasn't isn't asked for at every run.
   */
  boolean checkout(String repository, String ref, Path into) {
    synchronized (locks.computeIfAbsent(repository, r -> new Object())) {
      Path bare = cache.resolve(repository + ".git");
      Instant last = fetched.get(repository);
      boolean fresh = last != null && last.plus(timeToLive).isAfter(Instant.now());
      if (SHA.matcher(ref).matches() ? !has(bare, ref) : !fresh) {
        fetch(repository, bare);
      }
      return has(bare, ref)
          && ActionResolver.clone(bare.toString(), CredentialsProvider.getDefault(), ref, into);
    }
  }

  private static boolean has(Path bare, String ref) {
    if (!Files.isDirectory(bare)) {
      return false;
    }
    try (Git git = Git.open(bare.toFile())) {
      return ActionResolver.commit(git.getRepository(), "refs/heads/", ref) != null;
    } catch (IOException e) {
      return false;
    }
  }

  /** Fetches the repository's branches and tags into the cache, keeping what it had on failure. */
  private void fetch(String repository, Path bare) {
    String remote = url + "/" + repository + ".git";
    fetched.put(repository, Instant.now());
    try (Git git = Git.init().setBare(true).setDirectory(bare.toFile()).call()) {
      git.fetch()
          .setRemote(remote)
          .setRefSpecs(
              new RefSpec("+refs/heads/*:refs/heads/*"), new RefSpec("+refs/tags/*:refs/tags/*"))
          .call();
      LOG.info("Fetched {}", remote);
    } catch (GitAPIException | RuntimeException e) {
      LOG.info("Can't fetch {}: {}", remote, e.getMessage());
    }
  }
}
