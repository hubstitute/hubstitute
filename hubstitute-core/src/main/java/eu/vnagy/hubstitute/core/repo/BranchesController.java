package eu.vnagy.hubstitute.core.repo;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.Paginator;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.github.model.BranchWithProtection;
import eu.vnagy.hubstitute.core.github.model.ShortBranch;
import eu.vnagy.hubstitute.core.github.model.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Branches and tags, read from git (DESIGN.md §6). */
@RestController
public class BranchesController {

  private final Repos repos;
  private final RepoRepresentations representations;
  private final GitStorage git;
  private final Paginator paginator;

  public BranchesController(
      Repos repos, RepoRepresentations representations, GitStorage git, Paginator paginator) {
    this.repos = repos;
    this.representations = representations;
    this.git = git;
    this.paginator = paginator;
  }

  /**
   * {@code repos/list-branches}, by name. No branch is protected, so {@code protected=true} lists
   * none.
   */
  @GetMapping("/repos/{owner}/{repo}/branches")
  public ResponseEntity<List<ShortBranch>> listBranches(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestParam(name = "protected", required = false) String onlyProtected,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(name = "page", required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    Repo r = repos.get(owner, repo, caller).repo();
    List<ShortBranch> branches =
        "true".equals(onlyProtected)
            ? List.of()
            : git.branches(r.getId()).stream()
                .map(branch -> representations.shortBranch(r, branch))
                .toList();
    return paginator.page(branches, perPage, page, request);
  }

  /** {@code repos/get-branch}. Branch names may contain slashes. */
  @GetMapping("/repos/{owner}/{repo}/branches/{*branch}")
  public BranchWithProtection getBranch(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String branch,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.get(owner, repo, caller).repo();
    String name = branch.substring(1);
    GitStorage.Branch found =
        git.branch(r.getId(), name)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Branch not found"));
    return representations.branch(r, found, git.commit(r.getId(), found.sha()));
  }

  /** {@code repos/list-tags}, by name. */
  @GetMapping("/repos/{owner}/{repo}/tags")
  public ResponseEntity<List<Tag>> listTags(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(name = "page", required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    Repo r = repos.get(owner, repo, caller).repo();
    List<Tag> tags = git.tags(r.getId()).stream().map(tag -> representations.tag(r, tag)).toList();
    return paginator.page(tags, perPage, page, request);
  }
}
