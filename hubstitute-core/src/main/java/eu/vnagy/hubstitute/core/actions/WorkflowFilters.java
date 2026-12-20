package eu.vnagy.hubstitute.core.actions;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.eclipse.jgit.lib.Constants;

/**
 * The {@code push} and {@code pull_request} filters (DESIGN.md §8), as GitHub's "Workflow syntax"
 * documents them: {@code branches}, {@code tags}, {@code paths} and their {@code -ignore} forms.
 *
 * <p>Patterns are globs: {@code *} matches any characters but {@code /}, {@code **} any characters,
 * {@code ?} and {@code +} make the character before them optional or repeatable, {@code [...]} is a
 * character class, and {@code \} escapes. In a list, later patterns win over earlier ones, and one
 * starting with {@code !} excludes what it matches.
 */
final class WorkflowFilters {

  private WorkflowFilters() {}

  /** Whether a push of {@code ref}, changing {@code files}, passes the {@code push} filters. */
  static boolean push(Map<?, ?> config, String ref, Supplier<List<String>> files) {
    boolean branchFilters = config.containsKey("branches") || config.containsKey("branches-ignore");
    boolean tagFilters = config.containsKey("tags") || config.containsKey("tags-ignore");
    if (ref.startsWith(Constants.R_HEADS)) {
      // Only tag filters: branch pushes don't run the workflow, and the other way round.
      if (branchFilters) {
        if (!names(config, "branches", ref.substring(Constants.R_HEADS.length()))) {
          return false;
        }
      } else if (tagFilters) {
        return false;
      }
      return paths(config, files);
    }
    if (ref.startsWith(Constants.R_TAGS)) {
      // Paths aren't evaluated for tags.
      if (tagFilters) {
        return names(config, "tags", ref.substring(Constants.R_TAGS.length()));
      }
      return !branchFilters;
    }
    return false;
  }

  /** Whether a pull request into {@code baseBranch} passes the {@code pull_request} filters. */
  static boolean pullRequest(Map<?, ?> config, String baseBranch, Supplier<List<String>> files) {
    return names(config, "branches", baseBranch) && paths(config, files);
  }

  /** {@code key} (which must match) or {@code key-ignore} (which mustn't); neither passes all. */
  private static boolean names(Map<?, ?> config, String key, String name) {
    if (config.containsKey(key)) {
      return matches(patterns(config.get(key)), name);
    }
    if (config.containsKey(key + "-ignore")) {
      return !matches(patterns(config.get(key + "-ignore")), name);
    }
    return true;
  }

  /** {@code paths}: a changed file matches; {@code paths-ignore}: a changed file doesn't. */
  private static boolean paths(Map<?, ?> config, Supplier<List<String>> files) {
    if (config.containsKey("paths")) {
      List<String> patterns = patterns(config.get("paths"));
      return files.get().stream().anyMatch(file -> matches(patterns, file));
    }
    if (config.containsKey("paths-ignore")) {
      List<String> patterns = patterns(config.get("paths-ignore"));
      return files.get().stream().anyMatch(file -> !matches(patterns, file));
    }
    return true;
  }

  /** Whether the last pattern that matches is a positive one. */
  static boolean matches(List<String> patterns, String value) {
    boolean matched = false;
    for (String pattern : patterns) {
      boolean negated = pattern.startsWith("!");
      if (regex(negated ? pattern.substring(1) : pattern).matcher(value).matches()) {
        matched = !negated;
      }
    }
    return matched;
  }

  private static List<String> patterns(Object value) {
    return switch (value) {
      case List<?> list -> list.stream().map(String::valueOf).toList();
      case null -> List.of();
      default -> List.of(String.valueOf(value));
    };
  }

  static Pattern regex(String glob) {
    StringBuilder regex = new StringBuilder();
    int i = 0;
    while (i < glob.length()) {
      char c = glob.charAt(i);
      if (c == '*' && glob.startsWith("**/", i)) {
        regex.append("(?:.*/)?");
        i += 3;
      } else if (c == '*' && glob.startsWith("**", i)) {
        regex.append(".*");
        i += 2;
      } else if (c == '*') {
        regex.append("[^/]*");
        i++;
      } else if ((c == '?' || c == '+') && i > 0) {
        regex.append(c);
        i++;
      } else if (c == '[' && glob.indexOf(']', i + 1) > i) {
        int end = glob.indexOf(']', i + 1);
        regex.append('[').append(glob, i + 1, end).append(']');
        i = end + 1;
      } else if (c == '\\' && i + 1 < glob.length()) {
        regex.append(Pattern.quote(String.valueOf(glob.charAt(i + 1))));
        i += 2;
      } else {
        regex.append(Pattern.quote(String.valueOf(c)));
        i++;
      }
    }
    return Pattern.compile(regex.toString());
  }
}
