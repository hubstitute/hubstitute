package eu.vnagy.hubstitute.core.pull;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.Paginator;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.github.model.PullRequestMergeResult;
import eu.vnagy.hubstitute.core.github.model.PullRequestSimple;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Pull requests: list, create, get, update, merge, and whether one is merged. */
@RestController
public class PullRequestsController {

  private final PullRequests pulls;
  private final PullRequestRepresentations representations;
  private final Paginator paginator;

  public PullRequestsController(
      PullRequests pulls, PullRequestRepresentations representations, Paginator paginator) {
    this.pulls = pulls;
    this.representations = representations;
    this.paginator = paginator;
  }

  /** {@code pulls/list} */
  @GetMapping("/repos/{owner}/{repo}/pulls")
  public ResponseEntity<List<PullRequestSimple>> list(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestParam(required = false) String state,
      @RequestParam(required = false) String head,
      @RequestParam(required = false) String base,
      @RequestParam(required = false) String sort,
      @RequestParam(required = false) String direction,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    List<PullRequests.View> all =
        pulls.list(
            owner, repo, caller, new PullRequests.ListQuery(state, head, base, sort, direction));
    Paginator.Page<PullRequests.View> slice = paginator.slice(all, perPage, page, request);
    ResponseEntity.BodyBuilder response = ResponseEntity.ok();
    slice.link().ifPresent(link -> response.header("Link", link));
    return response.body(slice.items().stream().map(representations::simple).toList());
  }

  /** {@code pulls/create} */
  @PostMapping("/repos/{owner}/{repo}/pulls")
  public ResponseEntity<eu.vnagy.hubstitute.core.github.model.PullRequest> create(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestBody JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    var created =
        representations.pullRequest(
            pulls.create(owner, repo, caller, PullRequestRequest.create(body)));
    return ResponseEntity.created(created.url()).body(created);
  }

  /** {@code pulls/get} */
  @GetMapping("/repos/{owner}/{repo}/pulls/{pullNumber}")
  public eu.vnagy.hubstitute.core.github.model.PullRequest get(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String pullNumber,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.pullRequest(pulls.get(owner, repo, pullNumber, caller));
  }

  /** {@code pulls/update}: only what the body has changes. */
  @PatchMapping("/repos/{owner}/{repo}/pulls/{pullNumber}")
  public eu.vnagy.hubstitute.core.github.model.PullRequest update(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String pullNumber,
      @RequestBody JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.pullRequest(
        pulls.update(owner, repo, pullNumber, caller, PullRequestRequest.update(body)));
  }

  /**
   * {@code pulls/check-if-merged}: {@code 204} if merged, {@code 404} if not. The description
   * documents both without a body, so even an unknown pull request's {@code 404} has none.
   */
  @GetMapping("/repos/{owner}/{repo}/pulls/{pullNumber}/merge")
  public ResponseEntity<Void> checkIfMerged(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String pullNumber,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    boolean merged;
    try {
      merged = pulls.merged(owner, repo, pullNumber, caller);
    } catch (ApiException notFound) {
      merged = false;
    }
    return ResponseEntity.status(merged ? HttpStatus.NO_CONTENT : HttpStatus.NOT_FOUND).build();
  }

  /** {@code pulls/merge}; without a body, a merge commit with the default message. */
  @PutMapping("/repos/{owner}/{repo}/pulls/{pullNumber}/merge")
  public PullRequestMergeResult merge(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String pullNumber,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.merged(pulls.merge(owner, repo, pullNumber, caller, mergeRequest(body)));
  }

  private static PullRequests.MergeRequest mergeRequest(JsonNode body) {
    if (body == null || body.isNull() || body.isMissingNode()) {
      return new PullRequests.MergeRequest(null, null, null, PullRequestGit.Method.MERGE);
    }
    if (!body.isObject()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Problems parsing JSON");
    }
    return new PullRequests.MergeRequest(
        string(body, "commit_title"),
        string(body, "commit_message"),
        string(body, "sha"),
        PullRequests.method(string(body, "merge_method")));
  }

  private static String string(JsonNode body, String field) {
    JsonNode value = body.path(field);
    if (value.isMissingNode() || value.isNull()) {
      return null;
    }
    if (!value.isString()) {
      throw PullRequestRequest.invalid(field);
    }
    return value.stringValue();
  }
}
