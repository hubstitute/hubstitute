package eu.vnagy.hubstitute.core.compare;

import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.api.Paginator;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.gitdata.GitData;
import eu.vnagy.hubstitute.core.github.model.Commit;
import eu.vnagy.hubstitute.core.github.model.CommitComparison;
import eu.vnagy.hubstitute.core.github.model.CommitStats;
import eu.vnagy.hubstitute.core.github.model.DiffEntry;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.RepoRepresentations;
import eu.vnagy.hubstitute.core.repo.Repos;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code repos/compare-commits} and {@code repos/get-commit}. As GitHub's documentation describes:
 * without {@code page} or {@code per_page}, the last 250 commits; with them, a page of all commits,
 * and the files on the first page only. Always JSON: the {@code diff} and {@code patch} media types
 * aren't supported.
 */
@RestController
public class CompareController {

  /** GitHub's limit for the commits of an unpaginated comparison. */
  public static final int UNPAGINATED_COMMITS = 250;

  private final Repos repos;
  private final Comparisons comparisons;
  private final RepoRepresentations representations;
  private final ApiUrls urls;
  private final Paginator paginator;

  public CompareController(
      Repos repos,
      Comparisons comparisons,
      RepoRepresentations representations,
      ApiUrls urls,
      Paginator paginator) {
    this.repos = repos;
    this.comparisons = comparisons;
    this.representations = representations;
    this.urls = urls;
    this.paginator = paginator;
  }

  /**
   * {@code basehead} is {@code BASE...HEAD}, each a branch, tag or commit SHA, optionally as {@code
   * OWNER:REF}. hubstitute has no forks, so the owner must be the repository's.
   */
  @GetMapping("/repos/{owner}/{repo}/compare/{*basehead}")
  public ResponseEntity<CommitComparison> compare(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String basehead,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(name = "page", required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    Repo r = repos.get(owner, repo, caller).repo();
    String spec = basehead.substring(1);
    int dots = spec.indexOf("...");
    if (dots < 0) {
      throw GitData.notFound();
    }
    String base = ownRef(r, spec.substring(0, dots));
    String head = ownRef(r, spec.substring(dots + 3));
    Comparisons.Comparison comparison = comparisons.compare(r.getId(), base, head);

    List<GitStorage.Commit> commits = comparison.commits();
    ResponseEntity.BodyBuilder response = ResponseEntity.ok();
    if (perPage != null || page != null) {
      Paginator.Page<GitStorage.Commit> slice = paginator.slice(commits, perPage, page, request);
      slice.link().ifPresent(link -> response.header(HttpHeaders.LINK, link));
      commits = slice.items();
    } else if (commits.size() > UNPAGINATED_COMMITS) {
      commits = commits.subList(commits.size() - UNPAGINATED_COMMITS, commits.size());
    }

    int aheadBy = comparison.commits().size();
    String full = r.getFullName();
    String html = "/" + full + "/compare/" + ApiUrls.encode(spec);
    String login = r.getOwner().getLogin();
    return response.body(
        new CommitComparison(
            urls.apiUri("/repos/" + full + "/compare/" + ApiUrls.encode(spec)),
            urls.htmlUri(html),
            urls.htmlUri(
                "/"
                    + full
                    + "/compare/"
                    + login
                    + ":"
                    + comparison.base().sha()
                    + "..."
                    + login
                    + ":"
                    + comparison.head().sha()),
            urls.htmlUri(html + ".diff"),
            urls.htmlUri(html + ".patch"),
            representations.commit(r, comparison.base()),
            representations.commit(r, comparison.mergeBase()),
            status(aheadBy, comparison.behindBy()),
            aheadBy,
            comparison.behindBy(),
            aheadBy,
            commits.stream().map(commit -> representations.commit(r, commit)).toList(),
            Paginator.pageNumber(page) == 1
                ? comparison.files().stream()
                    .map(file -> diffEntry(r, comparison.head().sha(), file))
                    .toList()
                : List.of()));
  }

  /**
   * {@code repos/get-commit}: the commit, by SHA, branch or tag (a ref of one path segment), with
   * its files and stats from its first parent. Without {@code page} or {@code per_page}, the first
   * 300 files; with them, a page of up to 3000. Always JSON, as for comparisons.
   */
  @GetMapping("/repos/{owner}/{repo}/commits/{ref}")
  public ResponseEntity<Commit> commit(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String ref,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(name = "page", required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    Repo r = repos.get(owner, repo, caller).repo();
    Comparisons.CommitChanges changes = comparisons.commit(r.getId(), ref);
    List<Comparisons.FileChange> files = changes.files();
    ResponseEntity.BodyBuilder response = ResponseEntity.ok();
    if (perPage != null || page != null) {
      Paginator.Page<Comparisons.FileChange> slice = paginator.slice(files, perPage, page, request);
      slice.link().ifPresent(link -> response.header(HttpHeaders.LINK, link));
      files = slice.items();
    } else if (files.size() > Comparisons.MAX_FILES) {
      files = files.subList(0, Comparisons.MAX_FILES);
    }
    int additions = changes.files().stream().mapToInt(Comparisons.FileChange::additions).sum();
    int deletions = changes.files().stream().mapToInt(Comparisons.FileChange::deletions).sum();
    String sha = changes.commit().sha();
    Commit commit = representations.commit(r, changes.commit());
    return response.body(
        new Commit(
            commit.url(),
            commit.sha(),
            commit.nodeId(),
            commit.htmlUrl(),
            commit.commentsUrl(),
            commit.commit(),
            commit.author(),
            commit.committer(),
            commit.parents(),
            new CommitStats(additions, deletions, additions + deletions),
            files.stream().map(file -> diffEntry(r, sha, file)).toList()));
  }

  private DiffEntry diffEntry(Repo repo, String headSha, Comparisons.FileChange file) {
    String path = ApiUrls.encode(file.path());
    String full = repo.getFullName();
    return new DiffEntry(
        file.sha(),
        file.path(),
        DiffEntry.StatusEnum.fromValue(file.status()),
        file.additions(),
        file.deletions(),
        file.additions() + file.deletions(),
        urls.htmlUri("/" + full + "/blob/" + headSha + "/" + path),
        urls.htmlUri("/" + full + "/raw/" + headSha + "/" + path),
        URI.create(urls.api("/repos/" + full + "/contents/" + path + "?ref=" + headSha)),
        file.patch(),
        file.previousPath());
  }

  private static CommitComparison.StatusEnum status(int aheadBy, int behindBy) {
    if (aheadBy == 0 && behindBy == 0) {
      return CommitComparison.StatusEnum.IDENTICAL;
    }
    if (behindBy == 0) {
      return CommitComparison.StatusEnum.AHEAD;
    }
    return aheadBy == 0 ? CommitComparison.StatusEnum.BEHIND : CommitComparison.StatusEnum.DIVERGED;
  }

  /** {@code octo-org:main} is {@code main} in octo-org's repository; another owner has none. */
  private static String ownRef(Repo repo, String ref) {
    int colon = ref.indexOf(':');
    if (colon < 0) {
      return ref;
    }
    if (!ref.substring(0, colon)
        .toLowerCase(Locale.ROOT)
        .equals(repo.getOwner().getLogin().toLowerCase(Locale.ROOT))) {
      throw GitData.notFound();
    }
    return ref.substring(colon + 1);
  }
}
