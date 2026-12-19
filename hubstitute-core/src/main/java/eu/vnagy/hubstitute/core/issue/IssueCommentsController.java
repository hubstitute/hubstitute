package eu.vnagy.hubstitute.core.issue;

import eu.vnagy.hubstitute.core.api.Paginator;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Issue comments: per issue and repository-wide. */
@RestController
public class IssueCommentsController {

  private final Issues issues;
  private final IssueRepresentations representations;
  private final Paginator paginator;

  public IssueCommentsController(
      Issues issues, IssueRepresentations representations, Paginator paginator) {
    this.issues = issues;
    this.representations = representations;
    this.paginator = paginator;
  }

  /** {@code issues/list-comments} */
  @GetMapping("/repos/{owner}/{repo}/issues/{issueNumber}/comments")
  public ResponseEntity<List<eu.vnagy.hubstitute.core.github.model.IssueComment>> list(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String issueNumber,
      @RequestParam(required = false) String since,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    return page(issues.comments(owner, repo, issueNumber, caller, since), perPage, page, request);
  }

  /** {@code issues/list-comments-for-repo} */
  @GetMapping("/repos/{owner}/{repo}/issues/comments")
  public ResponseEntity<List<eu.vnagy.hubstitute.core.github.model.IssueComment>> listForRepo(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestParam(required = false) String sort,
      @RequestParam(required = false) String direction,
      @RequestParam(required = false) String since,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    return page(
        issues.repoComments(owner, repo, caller, sort, direction, since), perPage, page, request);
  }

  /** {@code issues/create-comment} */
  @PostMapping("/repos/{owner}/{repo}/issues/{issueNumber}/comments")
  public ResponseEntity<eu.vnagy.hubstitute.core.github.model.IssueComment> create(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String issueNumber,
      @RequestBody JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    var comment =
        representations.comment(
            issues.createComment(owner, repo, issueNumber, caller, Issues.commentBody(body)));
    return ResponseEntity.created(comment.url()).body(comment);
  }

  /** {@code issues/get-comment} */
  @GetMapping("/repos/{owner}/{repo}/issues/comments/{commentId}")
  public eu.vnagy.hubstitute.core.github.model.IssueComment get(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String commentId,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.comment(issues.comment(owner, repo, commentId, caller));
  }

  /** {@code issues/update-comment} */
  @PatchMapping("/repos/{owner}/{repo}/issues/comments/{commentId}")
  public eu.vnagy.hubstitute.core.github.model.IssueComment update(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String commentId,
      @RequestBody JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.comment(
        issues.updateComment(owner, repo, commentId, caller, Issues.commentBody(body)));
  }

  /** {@code issues/delete-comment} */
  @DeleteMapping("/repos/{owner}/{repo}/issues/comments/{commentId}")
  public ResponseEntity<Void> delete(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String commentId,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    issues.deleteComment(owner, repo, commentId, caller);
    return ResponseEntity.noContent().build();
  }

  private ResponseEntity<List<eu.vnagy.hubstitute.core.github.model.IssueComment>> page(
      List<IssueComment> all, String perPage, String page, HttpServletRequest request) {
    Paginator.Page<IssueComment> slice = paginator.slice(all, perPage, page, request);
    ResponseEntity.BodyBuilder response = ResponseEntity.ok();
    slice.link().ifPresent(link -> response.header("Link", link));
    return response.body(slice.items().stream().map(representations::comment).toList());
  }
}
