package eu.vnagy.hubstitute.core.issue;

import eu.vnagy.hubstitute.core.api.Paginator;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Labels: a repository's, and on issues and pull requests (DESIGN.md §5, "Labels"). */
@RestController
public class LabelsController {

  private static final String REPO = "/repos/{owner}/{repo}";
  private static final String ISSUE = REPO + "/issues/{number}/labels";

  private final Labels labels;
  private final IssueRepresentations representations;
  private final Paginator paginator;

  public LabelsController(
      Labels labels, IssueRepresentations representations, Paginator paginator) {
    this.labels = labels;
    this.representations = representations;
    this.paginator = paginator;
  }

  /** {@code issues/list-labels-for-repo}: by name. */
  @GetMapping(REPO + "/labels")
  public ResponseEntity<List<eu.vnagy.hubstitute.core.github.model.Label>> list(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    return paginator.page(represent(labels.list(owner, repo, caller)), perPage, page, request);
  }

  /** {@code issues/create-label} */
  @PostMapping(REPO + "/labels")
  public ResponseEntity<eu.vnagy.hubstitute.core.github.model.Label> create(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(representations.label(labels.create(owner, repo, caller, body)));
  }

  /** {@code issues/get-label} */
  @GetMapping(REPO + "/labels/{name}")
  public eu.vnagy.hubstitute.core.github.model.Label get(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String name,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.label(labels.get(owner, repo, name, caller));
  }

  /** {@code issues/update-label} */
  @PatchMapping(REPO + "/labels/{name}")
  public eu.vnagy.hubstitute.core.github.model.Label update(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String name,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.label(labels.update(owner, repo, name, caller, body));
  }

  /** {@code issues/delete-label} */
  @DeleteMapping(REPO + "/labels/{name}")
  public ResponseEntity<Void> delete(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String name,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    labels.delete(owner, repo, name, caller);
    return ResponseEntity.noContent().build();
  }

  /** {@code issues/list-labels-on-issue} */
  @GetMapping(ISSUE)
  public ResponseEntity<List<eu.vnagy.hubstitute.core.github.model.Label>> onIssue(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String number,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    return paginator.page(
        represent(labels.onIssue(owner, repo, number, caller)), perPage, page, request);
  }

  /** {@code issues/add-labels} */
  @PostMapping(ISSUE)
  public List<eu.vnagy.hubstitute.core.github.model.Label> add(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String number,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return represent(labels.add(owner, repo, number, caller, body));
  }

  /** {@code issues/set-labels} */
  @PutMapping(ISSUE)
  public List<eu.vnagy.hubstitute.core.github.model.Label> set(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String number,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return represent(labels.set(owner, repo, number, caller, body));
  }

  /** {@code issues/remove-label}: the labels left. */
  @DeleteMapping(ISSUE + "/{name}")
  public List<eu.vnagy.hubstitute.core.github.model.Label> remove(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String number,
      @PathVariable String name,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return represent(labels.remove(owner, repo, number, name, caller));
  }

  /** {@code issues/remove-all-labels} */
  @DeleteMapping(ISSUE)
  public ResponseEntity<Void> removeAll(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String number,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    labels.removeAll(owner, repo, number, caller);
    return ResponseEntity.noContent().build();
  }

  private List<eu.vnagy.hubstitute.core.github.model.Label> represent(List<Label> found) {
    return found.stream().map(representations::label).toList();
  }
}
