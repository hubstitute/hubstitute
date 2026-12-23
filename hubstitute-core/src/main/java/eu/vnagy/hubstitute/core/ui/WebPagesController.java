package eu.vnagy.hubstitute.core.ui;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.account.AccountRepository;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.repo.Repos;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.eclipse.jgit.lib.Constants;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriUtils;

/**
 * GitHub's web pages, at the paths the API's {@code html_url}s point at ({@code
 * {external-url}/{owner}/{repo}/issues/1}, …): a redirect to the web UI's page for the same thing,
 * so that a link opens a page, as on github.com. Paths the UI has no page for stay {@code 404}.
 *
 * <p>These patterns are less specific than the API's, which win wherever both match. Paths that
 * start with one of GitHub's API namespaces ({@link #API_NAMESPACES}) are never web pages, even
 * where no API endpoint matches: an unknown API path stays {@code 404}. Nor are hubstitute's own
 * paths, which start with an underscore. git's smart HTTP paths never get here: {@code
 * GitHttpFilter} answers them first.
 */
@RestController
public class WebPagesController {

  /**
   * Not {@code /_hubstitute/…}: a match here would keep Spring from looking further, at the UI's
   * redirect and resource handlers.
   */
  private static final String OWNER = "/{owner:[^_].*}";

  /**
   * The first segments of GitHub's API paths (api.github.com's and GitHub Enterprise Server's), and
   * of its other non-page paths. GitHub doesn't let anyone take these as a login either.
   */
  static final Set<String> API_NAMESPACES =
      Set.of(
          "admin",
          "advisories",
          "agents",
          "api",
          "app",
          "app-manifests",
          "applications",
          "apps",
          "assignments",
          "authorizations",
          "classrooms",
          "codes_of_conduct",
          "credentials",
          "emojis",
          "enterprise",
          "enterprises",
          "events",
          "feeds",
          "gists",
          "gitignore",
          "graphql",
          "installation",
          "issues",
          "licenses",
          "manage",
          "markdown",
          "marketplace_listing",
          "meta",
          "networks",
          "notifications",
          "octocat",
          "organizations",
          "orgs",
          "rate_limit",
          "repos",
          "repositories",
          "scim",
          "search",
          "teams",
          "user",
          "users",
          "versions",
          "zen");

  private final ApiUrls urls;
  private final AccountRepository accounts;
  private final Repos repos;
  private final GitStorage storage;

  public WebPagesController(
      ApiUrls urls, AccountRepository accounts, Repos repos, GitStorage storage) {
    this.urls = urls;
    this.accounts = accounts;
    this.repos = repos;
    this.storage = storage;
  }

  /** An organisation's page. The UI has none for users. */
  @GetMapping("/{login:[^_].*}")
  public ResponseEntity<Void> account(@PathVariable String login) {
    webPath(login);
    Account org = accounts.findOrganization(login).orElseThrow(ApiException::notFound);
    return to("/orgs/" + segment(org.getLogin()));
  }

  /** A repository's page; {@code /{owner}/{repo}.git} too, as on GitHub. */
  @GetMapping(OWNER + "/{repo}")
  public ResponseEntity<Void> repository(@PathVariable String owner, @PathVariable String repo) {
    return to(repo(owner, repo));
  }

  @GetMapping(OWNER + "/{repo}/issues")
  public ResponseEntity<Void> issues(@PathVariable String owner, @PathVariable String repo) {
    return to(repo(owner, repo) + "/issues");
  }

  /** An issue, or {@code new}: the UI has a page for opening one, as GitHub has. */
  @GetMapping(OWNER + "/{repo}/issues/{number}")
  public ResponseEntity<Void> issue(
      @PathVariable String owner, @PathVariable String repo, @PathVariable String number) {
    if (!number.equals("new")) {
      number(number);
    }
    return to(repo(owner, repo) + "/issues/" + number);
  }

  @GetMapping(OWNER + "/{repo}/pulls")
  public ResponseEntity<Void> pulls(@PathVariable String owner, @PathVariable String repo) {
    return to(repo(owner, repo) + "/pulls");
  }

  /**
   * A pull request: GitHub's path is singular, the UI's plural. Its tabs ({@code /files}, {@code
   * /commits}, …) open the pull request's page, which has no tabs.
   */
  @GetMapping({OWNER + "/{repo}/pull/{number}", OWNER + "/{repo}/pull/{number}/{tab}"})
  public ResponseEntity<Void> pull(
      @PathVariable String owner, @PathVariable String repo, @PathVariable String number) {
    return to(repo(owner, repo) + "/pulls/" + number(number));
  }

  @GetMapping(OWNER + "/{repo}/actions")
  public ResponseEntity<Void> actions(@PathVariable String owner, @PathVariable String repo) {
    return to(repo(owner, repo) + "/actions");
  }

  /** A run; a job's page is its run's, which shows every job. */
  @GetMapping({OWNER + "/{repo}/actions/runs/{id}", OWNER + "/{repo}/actions/runs/{id}/job/{job}"})
  public ResponseEntity<Void> run(
      @PathVariable String owner, @PathVariable String repo, @PathVariable String id) {
    return to(repo(owner, repo) + "/actions/runs/" + number(id));
  }

  /**
   * A directory or a file at a ref. GitHub's path doesn't say where the ref ends and the path
   * begins, as ref names may have slashes: the longest branch or tag the caller can see wins, and
   * else the first segment is the ref (a SHA, say).
   */
  @GetMapping({OWNER + "/{repo}/tree/{*refAndPath}", OWNER + "/{repo}/blob/{*refAndPath}"})
  public ResponseEntity<Void> code(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String refAndPath,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    String base = repo(owner, repo);
    String[] segments =
        Arrays.stream(refAndPath.split("/")).filter(s -> !s.isEmpty()).toArray(String[]::new);
    if (segments.length == 0) {
      throw ApiException.notFound();
    }
    int refLength = refLength(owner, stripGit(repo), segments, caller);
    String ref = String.join("/", Arrays.copyOfRange(segments, 0, refLength));
    String path = String.join("/", Arrays.copyOfRange(segments, refLength, segments.length));
    return to(base + "/code/" + segment(ref) + "/" + ApiUrls.encode(path));
  }

  /** How many of the segments name the ref: the longest branch or tag, else the first one. */
  private int refLength(String owner, String repo, String[] segments, AuthenticatedAccount caller) {
    Optional<Repos.Visible> visible = repos.find(owner, repo, caller);
    if (visible.isEmpty()) {
      return 1;
    }
    return storage.with(
        visible.get().repo().getId(),
        repository -> {
          for (int length = segments.length; length > 1; length--) {
            String name = String.join("/", Arrays.copyOfRange(segments, 0, length));
            if (repository.exactRef(Constants.R_HEADS + name) != null
                || repository.exactRef(Constants.R_TAGS + name) != null) {
              return length;
            }
          }
          return 1;
        });
  }

  /** The UI's path of a repository. */
  private static String repo(String owner, String repo) {
    webPath(owner);
    return "/repos/" + segment(owner) + "/" + segment(stripGit(repo));
  }

  /** Repository names can't end with {@code .git}: clone URLs may have it. */
  private static String stripGit(String repo) {
    return repo.endsWith(".git") ? repo.substring(0, repo.length() - ".git".length()) : repo;
  }

  /** A path under one of the API's namespaces isn't a web page, whatever it looks like. */
  private static void webPath(String first) {
    if (API_NAMESPACES.contains(first.toLowerCase(Locale.ROOT))) {
      throw ApiException.notFound();
    }
  }

  private static String number(String number) {
    if (!number.matches("[1-9][0-9]{0,18}")) {
      throw ApiException.notFound();
    }
    return number;
  }

  private static String segment(String value) {
    return UriUtils.encodePathSegment(value, StandardCharsets.UTF_8);
  }

  private ResponseEntity<Void> to(String page) {
    return ResponseEntity.status(HttpStatus.FOUND).location(urls.uiUri(page)).build();
  }
}
