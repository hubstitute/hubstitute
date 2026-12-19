package eu.vnagy.hubstitute.core.issue;

import eu.vnagy.hubstitute.core.api.Paginator;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.github.model.IssuesUpdate200Response;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Issues: list, create, get and update (including closing and reopening). */
@RestController
public class IssuesController {

  private final Issues issues;
  private final IssueRepresentations representations;
  private final Paginator paginator;

  public IssuesController(
      Issues issues, IssueRepresentations representations, Paginator paginator) {
    this.issues = issues;
    this.representations = representations;
    this.paginator = paginator;
  }

  /** {@code issues/list-for-repo} */
  @GetMapping("/repos/{owner}/{repo}/issues")
  public ResponseEntity<List<eu.vnagy.hubstitute.core.github.model.Issue>> list(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestParam(required = false) String state,
      @RequestParam(required = false) String milestone,
      @RequestParam(required = false) String assignee,
      @RequestParam(required = false) String type,
      @RequestParam(required = false) String creator,
      @RequestParam(required = false) String mentioned,
      @RequestParam(required = false) String labels,
      @RequestParam(name = "issue_field_values", required = false) String issueFieldValues,
      @RequestParam(required = false) String sort,
      @RequestParam(required = false) String direction,
      @RequestParam(required = false) String since,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    Issues.ListQuery query =
        new Issues.ListQuery(
            state,
            milestone,
            assignee,
            type,
            creator,
            mentioned,
            labels,
            issueFieldValues,
            sort,
            direction,
            since);
    List<Issue> all = issues.list(owner, repo, caller, query);
    Paginator.Page<Issue> slice = paginator.slice(all, perPage, page, request);
    ResponseEntity.BodyBuilder response = ResponseEntity.ok();
    slice.link().ifPresent(link -> response.header("Link", link));
    return response.body(slice.items().stream().map(representations::issue).toList());
  }

  /** {@code issues/create} */
  @PostMapping("/repos/{owner}/{repo}/issues")
  public ResponseEntity<eu.vnagy.hubstitute.core.github.model.Issue> create(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestBody JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    var issue =
        representations.issue(issues.create(owner, repo, caller, IssueRequest.create(body)));
    return ResponseEntity.created(issue.url()).body(issue);
  }

  /** {@code issues/get} */
  @GetMapping("/repos/{owner}/{repo}/issues/{issueNumber}")
  public eu.vnagy.hubstitute.core.github.model.Issue get(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String issueNumber,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.issue(issues.get(owner, repo, issueNumber, caller));
  }

  /** {@code issues/update}: only what the body has changes. */
  @PatchMapping("/repos/{owner}/{repo}/issues/{issueNumber}")
  public IssuesUpdate200Response update(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String issueNumber,
      @RequestBody JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.updated(
        issues.update(owner, repo, issueNumber, caller, IssueRequest.update(body)));
  }
}
