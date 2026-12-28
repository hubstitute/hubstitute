package eu.vnagy.hubstitute.core.actions;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.api.Paginator;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.github.model.ActionsListJobsForWorkflowRunAttempt200Response;
import eu.vnagy.hubstitute.core.github.model.ActionsListRepoWorkflows200Response;
import eu.vnagy.hubstitute.core.github.model.ActionsListWorkflowRunsForRepo200Response;
import eu.vnagy.hubstitute.core.github.model.ActionsRepositoryPermissions;
import eu.vnagy.hubstitute.core.github.model.AllowedActions;
import eu.vnagy.hubstitute.core.github.model.Job;
import eu.vnagy.hubstitute.core.github.model.WorkflowDispatchResponse;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.Repos;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** GitHub Actions: a repository's permissions, workflows, their runs, jobs and logs. */
@RestController
public class ActionsController {

  private static final String REPO = "/repos/{owner}/{repo}/actions";

  private final Repos repos;
  private final Workflows workflows;
  private final WorkflowRuns runs;
  private final GitStorage storage;
  private final ActionsRepresentations representations;
  private final Paginator paginator;
  private final ActionsPermissions permissions;
  private final ApiUrls urls;

  public ActionsController(
      Repos repos,
      Workflows workflows,
      WorkflowRuns runs,
      GitStorage storage,
      ActionsRepresentations representations,
      Paginator paginator,
      ActionsPermissions permissions,
      ApiUrls urls) {
    this.repos = repos;
    this.workflows = workflows;
    this.runs = runs;
    this.storage = storage;
    this.representations = representations;
    this.paginator = paginator;
    this.permissions = permissions;
    this.urls = urls;
  }

  /**
   * {@code actions/get-github-actions-permissions-repository}: {@code selected_actions_url} only
   * for {@code selected}, as GitHub documents it.
   */
  @GetMapping(REPO + "/permissions")
  public ActionsRepositoryPermissions getPermissions(
      @PathVariable String owner,
      @PathVariable String repo,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo found = permissions.get(owner, repo, caller);
    AllowedActions allowed = AllowedActions.fromValue(found.getAllowedActions());
    String selectedUrl =
        allowed == AllowedActions.SELECTED
            ? urls.api("/repos/" + found.getFullName() + "/actions/permissions/selected-actions")
            : null;
    return new ActionsRepositoryPermissions(
        found.isActionsEnabled(), allowed, selectedUrl, found.isShaPinningRequired());
  }

  /** {@code actions/set-github-actions-permissions-repository} */
  @PutMapping(REPO + "/permissions")
  public ResponseEntity<Void> setPermissions(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    permissions.set(owner, repo, caller, body);
    return ResponseEntity.noContent().build();
  }

  /** {@code actions/list-repo-workflows} */
  @GetMapping(REPO + "/workflows")
  public ResponseEntity<ActionsListRepoWorkflows200Response> listWorkflows(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    var visible = repos.get(owner, repo, caller);
    String defaultBranch = storage.defaultBranch(visible.repo().getId());
    List<Workflows.Known> all = workflows.all(visible.repo());
    Paginator.Page<Workflows.Known> slice = paginator.slice(all, perPage, page, request);
    return withLink(
        slice,
        new ActionsListRepoWorkflows200Response(
            all.size(),
            slice.items().stream().map(w -> representations.workflow(w, defaultBranch)).toList()));
  }

  /** {@code actions/get-workflow}: by ID or by file name. */
  @GetMapping(REPO + "/workflows/{workflowId}")
  public eu.vnagy.hubstitute.core.github.model.Workflow getWorkflow(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String workflowId,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    var visible = repos.get(owner, repo, caller);
    return representations.workflow(
        workflows.get(visible.repo(), workflowId), storage.defaultBranch(visible.repo().getId()));
  }

  /**
   * {@code actions/create-workflow-dispatch}: answers with the new run, as the description has it.
   */
  @PostMapping(REPO + "/workflows/{workflowId}/dispatches")
  public WorkflowDispatchResponse dispatch(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String workflowId,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.dispatched(runs.dispatch(owner, repo, workflowId, caller, body));
  }

  /** {@code actions/list-workflow-runs-for-repo} */
  @GetMapping(REPO + "/runs")
  public ResponseEntity<ActionsListWorkflowRunsForRepo200Response> listRuns(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestParam Map<String, String> query,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    return runs(owner, repo, null, query, caller, request);
  }

  /** {@code actions/list-workflow-runs} */
  @GetMapping(REPO + "/workflows/{workflowId}/runs")
  public ResponseEntity<ActionsListWorkflowRunsForRepo200Response> listWorkflowRuns(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String workflowId,
      @RequestParam Map<String, String> query,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    return runs(owner, repo, workflowId, query, caller, request);
  }

  private ResponseEntity<ActionsListWorkflowRunsForRepo200Response> runs(
      String owner,
      String repo,
      String workflowId,
      Map<String, String> query,
      AuthenticatedAccount caller,
      HttpServletRequest request) {
    WorkflowRuns.Runs found =
        runs.list(
            owner,
            repo,
            workflowId,
            caller,
            new WorkflowRuns.RunQuery(
                query.get("actor"),
                query.get("branch"),
                query.get("event"),
                query.get("status"),
                query.get("created"),
                query.get("head_sha"),
                query.get("check_suite_id")));
    return page(found, query.get("per_page"), query.get("page"), request);
  }

  /**
   * hubstitute's own, for the web UI: the runs an issue's or pull request's events triggered,
   * newest first, as {@code GET …/actions/runs} lists runs.
   */
  @GetMapping("/_hubstitute/ui/api/repos/{owner}/{repo}/issues/{number}/runs")
  public ResponseEntity<ActionsListWorkflowRunsForRepo200Response> issueRuns(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String number,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    WorkflowRuns.Runs found = runs.ofIssue(owner, repo, number, caller);
    return page(found, perPage, page, request);
  }

  /** A page of runs, with its {@code Link} header. */
  private ResponseEntity<ActionsListWorkflowRunsForRepo200Response> page(
      WorkflowRuns.Runs found, String perPage, String page, HttpServletRequest request) {
    Paginator.Page<WorkflowRun> slice = paginator.slice(found.runs(), perPage, page, request);
    return withLink(
        slice,
        new ActionsListWorkflowRunsForRepo200Response(
            found.runs().size(),
            representations.runs(
                new WorkflowRuns.Runs(
                    found.visible(),
                    found.defaultBranch(),
                    found.authenticated(),
                    slice.items(),
                    found.headCommits()))));
  }

  /** {@code actions/get-workflow-run} */
  @GetMapping(REPO + "/runs/{runId}")
  public eu.vnagy.hubstitute.core.github.model.WorkflowRun getRun(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String runId,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.runs(runs.get(owner, repo, runId, caller)).getFirst();
  }

  /** {@code actions/cancel-workflow-run}: {@code 202}; the run ends {@code cancelled} later. */
  @PostMapping(REPO + "/runs/{runId}/cancel")
  public ResponseEntity<Map<String, Object>> cancel(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String runId,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    runs.cancel(owner, repo, runId, caller);
    return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of());
  }

  /** {@code actions/re-run-workflow}: {@code 201}; the run is {@code queued} again. */
  @PostMapping(REPO + "/runs/{runId}/rerun")
  public ResponseEntity<Map<String, Object>> rerun(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String runId,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    runs.rerun(owner, repo, runId, caller);
    return ResponseEntity.status(HttpStatus.CREATED).body(Map.of());
  }

  /** {@code actions/get-workflow-run-attempt} */
  @GetMapping(REPO + "/runs/{runId}/attempts/{attempt}")
  public eu.vnagy.hubstitute.core.github.model.WorkflowRun getAttempt(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String runId,
      @PathVariable String attempt,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.attempt(runs.attempt(owner, repo, runId, attempt, caller));
  }

  /** {@code actions/list-jobs-for-workflow-run-attempt} */
  @GetMapping(REPO + "/runs/{runId}/attempts/{attempt}/jobs")
  public ResponseEntity<ActionsListJobsForWorkflowRunAttempt200Response> listAttemptJobs(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String runId,
      @PathVariable String attempt,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    return jobs(runs.attemptJobs(owner, repo, runId, attempt, caller), perPage, page, request);
  }

  /**
   * {@code actions/list-jobs-for-workflow-run}: the latest attempt's jobs, or with {@code
   * filter=all} every attempt's.
   */
  @GetMapping(REPO + "/runs/{runId}/jobs")
  public ResponseEntity<ActionsListJobsForWorkflowRunAttempt200Response> listJobs(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String runId,
      @RequestParam(required = false) String filter,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    if (filter != null && !filter.equals("latest") && !filter.equals("all")) {
      throw ApiException.validationFailed(ApiException.FieldError.invalid("Job", "filter"));
    }
    return jobs(
        runs.jobs(owner, repo, runId, "all".equals(filter), caller), perPage, page, request);
  }

  /** A page of jobs, with its {@code Link} header. */
  private ResponseEntity<ActionsListJobsForWorkflowRunAttempt200Response> jobs(
      List<WorkflowJob> all, String perPage, String page, HttpServletRequest request) {
    Paginator.Page<WorkflowJob> slice = paginator.slice(all, perPage, page, request);
    return withLink(
        slice,
        new ActionsListJobsForWorkflowRunAttempt200Response(
            all.size(), slice.items().stream().map(representations::job).toList()));
  }

  /** {@code actions/get-job-for-workflow-run} */
  @GetMapping(REPO + "/jobs/{jobId}")
  public Job getJob(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String jobId,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.job(runs.job(owner, repo, jobId, caller));
  }

  /**
   * {@code actions/download-job-logs-for-workflow-run}: a redirect to the log, which needs no
   * credentials, as GitHub's.
   */
  @GetMapping(REPO + "/jobs/{jobId}/logs")
  public ResponseEntity<Void> downloadJobLogs(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String jobId,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    WorkflowJob job = runs.job(owner, repo, jobId, caller);
    return ResponseEntity.status(HttpStatus.FOUND).location(representations.logUrl(job)).build();
  }

  /** Where {@link #downloadJobLogs} redirects to: the job's log, as text. */
  @GetMapping("/_hubstitute/logs/{jobId}/{token}")
  public ResponseEntity<String> log(@PathVariable String jobId, @PathVariable String token) {
    long id;
    try {
      id = Long.parseLong(jobId);
    } catch (NumberFormatException e) {
      throw ApiException.notFound();
    }
    return runs.log(id, token)
        .map(log -> ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(log))
        .orElseThrow(ApiException::notFound);
  }

  private static <T, B> ResponseEntity<B> withLink(Paginator.Page<T> slice, B body) {
    ResponseEntity.BodyBuilder response = ResponseEntity.ok();
    slice.link().ifPresent(link -> response.header("Link", link));
    return response.body(body);
  }
}
