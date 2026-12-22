package eu.vnagy.hubstitute.executor.act;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.RefSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * Resolves a workflow's {@code uses: owner/repo[/path]@ref} actions (DESIGN.md §8): each is cloned,
 * at its ref, from hubstitute's own git server, or, if hubstitute doesn't have the repository or
 * the ref, from the fallback server ({@link FallbackActions}), and handed to act with {@code
 * --local-repository}. The {@code uses:} of the actions it finds are resolved too: of remote
 * actions, and of local ones ({@code uses: ./path}, from the run's checkout).
 *
 * <p>An action found nowhere is {@linkplain Resolution#missing() missing}, except {@code
 * actions/checkout}: act checks out the run's repository itself, without it.
 */
final class ActionResolver {

  private static final Logger LOG = LoggerFactory.getLogger(ActionResolver.class);

  private static final Pattern REMOTE_ACTION =
      Pattern.compile("^([A-Za-z0-9-_.]+)/([A-Za-z0-9-_.]+)((?:/[^@]+)?)@(.+)$");

  /** act checks out the run's repository for this one itself. */
  private static final String CHECKOUT = "actions/checkout";

  /**
   * @param resolved the clones, by {@code owner/repo@ref}, as act's {@code --local-repository}
   *     takes them
   * @param missing the actions ({@code owner/repo@ref}) found neither on hubstitute nor on the
   *     fallback server
   */
  record Resolution(Map<String, Path> resolved, List<String> missing) {}

  private final String gitBase;
  private final CredentialsProvider credentials;
  private final Path directory;
  private final FallbackActions fallback;

  /**
   * @param gitBase where repositories are cloned from: {@code <gitBase>/<owner>/<repo>.git}
   * @param directory where the clones go
   * @param fallback where actions hubstitute doesn't have come from; null for nowhere
   */
  ActionResolver(
      String gitBase, CredentialsProvider credentials, Path directory, FallbackActions fallback) {
    this.gitBase = gitBase;
    this.credentials = credentials;
    this.directory = directory;
    this.fallback = fallback;
  }

  /** The workflow's actions; local ones are read from {@code workspace}, the run's checkout. */
  Resolution resolve(String workflow, Path workspace) {
    Map<String, Path> resolved = new LinkedHashMap<>();
    List<String> missing = new ArrayList<>();
    Set<String> tried = new HashSet<>();
    Deque<String> pending = new ArrayDeque<>(uses(workflow));
    while (!pending.isEmpty()) {
      String uses = pending.pop();
      if (!tried.add(uses)) {
        continue;
      }
      if (uses.startsWith("./")) {
        Path action = workspace.resolve(uses).normalize();
        if (action.startsWith(workspace)) {
          pending.addAll(uses(metadata(action)));
        }
        continue;
      }
      Matcher action = REMOTE_ACTION.matcher(uses);
      if (!action.matches()) {
        continue;
      }
      String repository = action.group(1) + "/" + action.group(2);
      String ref = action.group(4);
      String key = repository + "@" + ref;
      // Another action of the same repository and ref is in the same clone.
      Path clone = resolved.get(key);
      if (clone == null) {
        clone = directory.resolve(String.valueOf(tried.size()));
        if (!clone(gitBase + "/" + repository + ".git", credentials, ref, clone)
            && (fallback == null || !fallback.checkout(repository, ref, clone))) {
          if (repository.equals(CHECKOUT)) {
            LOG.info("{} is neither on hubstitute nor on the fallback: left to act", key);
          } else if (!missing.contains(key)) {
            missing.add(key);
          }
          continue;
        }
        resolved.put(key, clone);
      }
      String path = action.group(3).isEmpty() ? "" : action.group(3).substring(1);
      pending.addAll(uses(metadata(clone.resolve(path))));
    }
    return new Resolution(resolved, missing);
  }

  /**
   * Fetches the repository's branches and tags into a new one, and checks out {@code ref} (a
   * branch, a tag or a commit) there. Not a clone: JGit's clone needs a default branch, and an
   * action's repository may have only tags (a mirror of its releases). False if the repository
   * can't be fetched or hasn't the ref; {@code into} is left as it is then, maybe half-made.
   */
  static boolean clone(String url, CredentialsProvider credentials, String ref, Path into) {
    try {
      deleteIfExists(into);
      try (Git git = Git.init().setDirectory(into.toFile()).call()) {
        git.fetch()
            .setRemote(url)
            .setCredentialsProvider(credentials)
            .setRefSpecs(
                new RefSpec("+refs/heads/*:refs/remotes/origin/*"),
                new RefSpec("+refs/tags/*:refs/tags/*"))
            .call();
        ObjectId commit = commit(git.getRepository(), "refs/remotes/origin/", ref);
        if (commit == null) {
          LOG.info("{} has no {}", url, ref);
          return false;
        }
        git.checkout().setName(commit.name()).call();
        return true;
      }
    } catch (GitAPIException | IOException | RuntimeException e) {
      LOG.info("Can't fetch {}: {}", url, e.getMessage());
      return false;
    }
  }

  /** The commit {@code ref} names: a branch (under {@code branches}), a tag, or a commit's SHA. */
  static ObjectId commit(Repository repository, String branches, String ref) throws IOException {
    for (String candidate : List.of(branches + ref, "refs/tags/" + ref, ref)) {
      try {
        ObjectId commit = repository.resolve(candidate + "^{commit}");
        if (commit != null) {
          return commit;
        }
      } catch (org.eclipse.jgit.errors.MissingObjectException
          | org.eclipse.jgit.errors.RevisionSyntaxException e) {
        // Not this one: a SHA whose commit isn't there, or no ref name at all.
      }
    }
    return null;
  }

  private static void deleteIfExists(Path path) throws IOException {
    if (Files.exists(path)) {
      try (var paths = Files.walk(path)) {
        for (Path each : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
          Files.delete(each);
        }
      }
    }
  }

  private static String metadata(Path action) {
    for (String name : List.of("action.yml", "action.yaml")) {
      Path file = action.resolve(name);
      if (Files.isRegularFile(file)) {
        try {
          return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
          return "";
        }
      }
    }
    return "";
  }

  /** Every {@code uses:} in a workflow or action file. */
  static List<String> uses(String yaml) {
    Object document;
    try {
      document = new Yaml(new SafeConstructor(new LoaderOptions())).load(yaml);
    } catch (YAMLException e) {
      return List.of();
    }
    List<String> uses = new ArrayList<>();
    collect(document, uses);
    return uses;
  }

  private static void collect(Object node, List<String> uses) {
    if (node instanceof Map<?, ?> map) {
      map.forEach((key, value) -> {
        if ("uses".equals(key) && value instanceof String action) {
          uses.add(action);
        } else {
          collect(value, uses);
        }
      });
    } else if (node instanceof List<?> list) {
      list.forEach(item -> collect(item, uses));
    }
  }
}
