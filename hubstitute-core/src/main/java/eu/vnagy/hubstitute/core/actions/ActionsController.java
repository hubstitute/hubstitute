package eu.vnagy.hubstitute.core.actions;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.Paginator;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.github.model.ActionsListJobsForWorkflowRun200Response;
import eu.vnagy.hubstitute.core.github.model.ActionsListRepoWorkflows200Response;
import eu.vnagy.hubstitute.core.github.model.ActionsListWorkflowRunsForRepo200Response;
import eu.vnagy.hubstitute.core.github.model.Job;
import eu.vnagy.hubstitute.core.github.model.WorkflowDispatchResponse;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** GitHub Actions: workflows, their runs, jobs and logs (DESIGN.md §8). */
@RestController
public class ActionsController {

  private static final String REPO = "/repos/{owner}/{repo}/actions";

  private final Repos repos;
  private final Workflows workflows;
  private final WorkflowRuns runs;
  private final GitStorage storage;
  private final ActionsRepresentations representations;
  private final Paginator paginator;

  public ActionsController(
      Repos repos,
      Workflows workflows,
      WorkflowRuns runs,
      GitStorage storage,
      ActionsRepresentations representations,
      Paginator paginator) {
    this.repos = repos;
    this.workflows = workflows;
    this.runs = runs;
    this.storage = storage;
    this.representations = representations;
    this.paginator = paginator;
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
    Paginator.Page<WorkflowRun> slice =
        paginator.slice(found.runs(), query.get("per_page"), query.get("page"), request);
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

  /**
   * {@code actions/list-jobs-for-workflow-run}. Runs have one attempt, so {@code filter=latest} and
   * {@code all} are the same.
   */
  @GetMapping(REPO + "/runs/{runId}/jobs")
  public ResponseEntity<ActionsListJobsForWorkflowRun200Response> listJobs(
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
    List<WorkflowJob> all = runs.jobs(owner, repo, runId, caller);
    Paginator.Page<WorkflowJob> slice = paginator.slice(all, perPage, page, request);
    return withLink(
        slice,
        new ActionsListJobsForWorkflowRun200Response(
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
