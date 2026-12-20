package eu.vnagy.hubstitute.core.gitdata;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.RefChange;
import eu.vnagy.hubstitute.core.github.model.GitCreateRefRequest;
import eu.vnagy.hubstitute.core.github.model.GitRef;
import eu.vnagy.hubstitute.core.github.model.GitUpdateRefRequest;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.Repos;
import java.util.List;
import org.eclipse.jgit.lib.Constants;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Git Data API's refs. Paths name refs without their {@code refs/} ({@code heads/main}); bodies
 * and responses with it ({@code refs/heads/main}). Changing a ref counts as a push ({@code
 * pushed_at}).
 */
@RestController
public class RefsController {

  private final Repos repos;
  private final GitData git;
  private final GitDataRepresentations representations;

  public RefsController(Repos repos, GitData git, GitDataRepresentations representations) {
    this.repos = repos;
    this.git = git;
    this.representations = representations;
  }

  /** {@code git/get-ref}. */
  @GetMapping("/repos/{owner}/{repo}/git/ref/{*ref}")
  public GitRef getRef(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String ref,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.get(owner, repo, caller).repo();
    return representations.ref(r, git.ref(r.getId(), fullName(ref)).orElseThrow(GitData::notFound));
  }

  /**
   * {@code git/list-matching-refs}: the refs whose names start with {@code ref}, as a plain prefix
   * ({@code heads/feat} matches {@code heads/feature}); all refs without one.
   */
  @GetMapping("/repos/{owner}/{repo}/git/matching-refs/{*ref}")
  public List<GitRef> listMatchingRefs(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String ref,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.get(owner, repo, caller).repo();
    return refs(r, fullName(ref));
  }

  /**
   * {@code GET /repos/{owner}/{repo}/git/refs[/{ref}]}: the older form of these two, which GitHub
   * still serves and clients such as {@code hub4j/github-api} use. A ref named exactly so is
   * answered as {@code git/get-ref} would; otherwise the refs that start with it, as a list.
   * Nothing matching is a {@code 404}.
   */
  @GetMapping("/repos/{owner}/{repo}/git/refs/{*ref}")
  public Object getRefs(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String ref,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.get(owner, repo, caller).repo();
    String name = fullName(ref);
    return git.ref(r.getId(), name)
        .<Object>map(exact -> representations.ref(r, exact))
        .orElseGet(() -> {
          List<GitRef> matching = refs(r, name);
          if (matching.isEmpty()) {
            throw GitData.notFound();
          }
          return matching;
        });
  }

  /** {@code git/create-ref}. Not in an empty repository, as GitHub's documentation says. */
  @PostMapping("/repos/{owner}/{repo}/git/refs")
  public ResponseEntity<GitRef> createRef(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestBody GitCreateRefRequest request,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.requireWrite(owner, repo, caller).repo();
    if (request.ref() == null) {
      throw ApiException.validationFailed(FieldError.missing("Reference", "ref"));
    }
    if (request.sha() == null) {
      throw ApiException.validationFailed(FieldError.missing("Reference", "sha"));
    }
    GitData.Ref created = git.createRef(r.getId(), request.ref(), request.sha());
    repos.pushed(r.getId(), caller, new RefChange(created.name(), null, created.sha()));
    return ResponseEntity.created(representations.refUrl(r, created.name()))
        .body(representations.ref(r, created));
  }

  /** {@code git/update-ref}: fast-forwards only, unless {@code force}. */
  @PatchMapping("/repos/{owner}/{repo}/git/refs/{*ref}")
  public GitRef updateRef(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String ref,
      @RequestBody GitUpdateRefRequest request,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.requireWrite(owner, repo, caller).repo();
    if (request.sha() == null) {
      throw ApiException.validationFailed(FieldError.missing("Reference", "sha"));
    }
    String before = git.ref(r.getId(), fullName(ref)).map(GitData.Ref::sha).orElse(null);
    GitData.Ref updated =
        git.updateRef(
            r.getId(), fullName(ref), request.sha(), Boolean.TRUE.equals(request.force()));
    repos.pushed(r.getId(), caller, new RefChange(updated.name(), before, updated.sha()));
    return representations.ref(r, updated);
  }

  /**
   * {@code git/delete-ref}. The description's {@code 422} (a ref that doesn't exist) has no body,
   * so hubstitute sends none.
   */
  @DeleteMapping("/repos/{owner}/{repo}/git/refs/{*ref}")
  public ResponseEntity<Void> deleteRef(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String ref,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.requireWrite(owner, repo, caller).repo();
    String before = git.ref(r.getId(), fullName(ref)).map(GitData.Ref::sha).orElse(null);
    try {
      git.deleteRef(r.getId(), fullName(ref));
    } catch (ApiException e) {
      if (e.status() == HttpStatus.UNPROCESSABLE_CONTENT) {
        return ResponseEntity.unprocessableContent().build();
      }
      throw e;
    }
    repos.pushed(r.getId(), caller, new RefChange(fullName(ref), before, null));
    return ResponseEntity.noContent().build();
  }

  private List<GitRef> refs(Repo r, String prefix) {
    return git.refs(r.getId(), prefix).stream()
        .map(found -> representations.ref(r, found))
        .toList();
  }

  /** {@code /heads/main} (a path's rest) is {@code refs/heads/main}. */
  private static String fullName(String pathRest) {
    String name = pathRest.startsWith("/") ? pathRest.substring(1) : pathRest;
    return Constants.R_REFS + name;
  }
}
