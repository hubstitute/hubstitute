package eu.vnagy.hubstitute.executor.act;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * Resolves a workflow's {@code uses: owner/repo[/path]@ref} actions from hubstitute's own git
 * server (DESIGN.md §8): each is cloned, at its ref, and handed to act with {@code
 * --local-repository}. Composite actions' own {@code uses:} are resolved too. An action hubstitute
 * doesn't have is left to act, which would fetch it from github.com.
 */
final class ActionResolver {

  private static final Logger LOG = LoggerFactory.getLogger(ActionResolver.class);

  private static final Pattern REMOTE_ACTION =
      Pattern.compile("^([A-Za-z0-9-_.]+)/([A-Za-z0-9-_.]+)((?:/[^@]+)?)@(.+)$");

  private final String gitBase;
  private final CredentialsProvider credentials;
  private final Path directory;

  /**
   * @param gitBase where repositories are cloned from: {@code <gitBase>/<owner>/<repo>.git}
   * @param directory where the clones go
   */
  ActionResolver(String gitBase, CredentialsProvider credentials, Path directory) {
    this.gitBase = gitBase;
    this.credentials = credentials;
    this.directory = directory;
  }

  /** The clones, by {@code owner/repo@ref}, as act's {@code --local-repository} takes them. */
  Map<String, Path> resolve(String workflow) {
    Map<String, Path> resolved = new LinkedHashMap<>();
    Map<String, Boolean> tried = new LinkedHashMap<>();
    Deque<String> pending = new ArrayDeque<>(uses(workflow));
    while (!pending.isEmpty()) {
      Matcher action = REMOTE_ACTION.matcher(pending.pop());
      if (!action.matches()) {
        continue;
      }
      String repository = action.group(1) + "/" + action.group(2);
      String key = repository + "@" + action.group(4);
      if (tried.putIfAbsent(key, Boolean.TRUE) != null) {
        continue;
      }
      Path clone = directory.resolve(String.valueOf(tried.size()));
      if (!clone(repository, action.group(4), clone)) {
        continue;
      }
      resolved.put(key, clone);
      String path = action.group(3).isEmpty() ? "" : action.group(3).substring(1);
      pending.addAll(uses(metadata(clone.resolve(path))));
    }
    return resolved;
  }

  /**
   * Fetches the repository's branches and tags into a new one. Not a clone: JGit's clone needs a
   * default branch, and an action's repository may have only tags (a mirror of its releases).
   */
  private boolean clone(String repository, String ref, Path into) {
    String url = gitBase + "/" + repository + ".git";
    try (Git git = Git.init().setDirectory(into.toFile()).call()) {
      git.fetch()
          .setRemote(url)
          .setCredentialsProvider(credentials)
          .setRefSpecs(
              new RefSpec("+refs/heads/*:refs/remotes/origin/*"),
              new RefSpec("+refs/tags/*:refs/tags/*"))
          .call();
      Repository repo = git.getRepository();
      ObjectId commit = null;
      for (String candidate : List.of("refs/remotes/origin/" + ref, "refs/tags/" + ref, ref)) {
        commit = repo.resolve(candidate + "^{commit}");
        if (commit != null) {
          break;
        }
      }
      if (commit == null) {
        LOG.info("{} has no {}: left to act", repository, ref);
        return false;
      }
      git.checkout().setName(commit.name()).call();
      return true;
    } catch (GitAPIException | IOException | RuntimeException e) {
      LOG.info("{} isn't on hubstitute ({}): left to act", repository, e.getMessage());
      return false;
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
    List<String> uses = new java.util.ArrayList<>();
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
