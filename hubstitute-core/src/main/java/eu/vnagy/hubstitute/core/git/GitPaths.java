package eu.vnagy.hubstitute.core.git;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The smart HTTP paths of a repository (DESIGN.md §7): {@code /{owner}/{repo}.git/info/refs},
 * {@code …/git-upload-pack} and {@code …/git-receive-pack}. As on GitHub, the {@code .git} may be
 * left out. No REST path looks like these.
 */
public final class GitPaths {

  private static final Pattern PATH =
      Pattern.compile(
          "^/([^/]+)/([^/]+?)(?:\\.git)?/(info/refs|git-upload-pack|git-receive-pack)$");

  /** What a git client needs to send credentials. */
  public static final String BASIC_CHALLENGE = "Basic realm=\"hubstitute\"";

  private GitPaths() {}

  /**
   * @param service {@code info/refs}, {@code git-upload-pack} or {@code git-receive-pack}
   * @param push whether the request is part of a push
   */
  public record Request(String owner, String repo, String service, boolean push) {}

  public static boolean matches(HttpServletRequest request) {
    return parse(request).isPresent();
  }

  public static Optional<Request> parse(HttpServletRequest request) {
    Matcher matcher = PATH.matcher(path(request));
    if (!matcher.matches()) {
      return Optional.empty();
    }
    String service = matcher.group(3);
    String query = request.getQueryString();
    boolean push =
        service.equals("git-receive-pack")
            || (service.equals("info/refs")
                && query != null
                && query.contains("service=git-receive-pack"));
    return Optional.of(new Request(matcher.group(1), matcher.group(2), service, push));
  }

  private static String path(HttpServletRequest request) {
    return request.getRequestURI().substring(request.getContextPath().length());
  }
}
