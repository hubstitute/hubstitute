package eu.vnagy.hubstitute.core.actions;

import static eu.vnagy.hubstitute.core.account.UserRepresentations.timestamp;

import eu.vnagy.hubstitute.core.account.UserRepresentations;
import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.api.NodeIds;
import eu.vnagy.hubstitute.core.github.model.Job;
import eu.vnagy.hubstitute.core.github.model.JobStepsInner;
import eu.vnagy.hubstitute.core.github.model.MinimalRepository;
import eu.vnagy.hubstitute.core.github.model.NullableSimpleCommit;
import eu.vnagy.hubstitute.core.github.model.NullableSimpleCommitAuthor;
import eu.vnagy.hubstitute.core.github.model.NullableSimpleCommitCommitter;
import eu.vnagy.hubstitute.core.github.model.PullRequestMinimal;
import eu.vnagy.hubstitute.core.github.model.PullRequestMinimalHead;
import eu.vnagy.hubstitute.core.github.model.PullRequestMinimalHeadRepo;
import eu.vnagy.hubstitute.core.github.model.WorkflowDispatchResponse;
import eu.vnagy.hubstitute.core.pull.PullRequest;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.RepoRepresentations;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;

/** Workflows, runs and jobs, as GitHub's API represents them. */
@Component
public class ActionsRepresentations {

  private final ApiUrls urls;
  private final UserRepresentations users;
  private final RepoRepresentations repos;

  public ActionsRepresentations(
      ApiUrls urls, UserRepresentations users, RepoRepresentations repos) {
    this.urls = urls;
    this.users = users;
    this.repos = repos;
  }

  /**
   * A workflow. Its file gone from the default branch, it's {@code deleted}; hubstitute doesn't
   * disable workflows.
   */
  public eu.vnagy.hubstitute.core.github.model.Workflow workflow(
      Workflows.Known known, String defaultBranch) {
    Workflow workflow = known.workflow();
    Repo repo = workflow.getRepository();
    String html = repoHtml(repo);
    return new eu.vnagy.hubstitute.core.github.model.Workflow(
        Math.toIntExact(workflow.getId()),
        NodeIds.of("Workflow", workflow.getId()),
        known.name(),
        workflow.getPath(),
        known.active()
            ? eu.vnagy.hubstitute.core.github.model.Workflow.StateEnum.ACTIVE
            : eu.vnagy.hubstitute.core.github.model.Workflow.StateEnum.DELETED,
        timestamp(workflow.getCreatedAt()),
        timestamp(workflow.getUpdatedAt()),
        workflowUrl(workflow),
        html + "/blob/" + ApiUrls.encode(defaultBranch) + "/" + workflow.getPath(),
        html + "/workflows/" + ApiUrls.encode(workflow.getFileName()) + "/badge.svg",
        known.active() ? null : timestamp(workflow.getUpdatedAt()));
  }

  public List<eu.vnagy.hubstitute.core.github.model.WorkflowRun> runs(WorkflowRuns.Runs runs) {
    MinimalRepository repository =
        repos.minimal(runs.visible(), runs.defaultBranch(), runs.authenticated());
    return runs.runs().stream()
        .map(run -> run(run, null, repository, runs.headCommits().get(run.getHeadSha())))
        .toList();
  }

  /** An attempt of a run: the run, or an earlier attempt as it ended. */
  public eu.vnagy.hubstitute.core.github.model.WorkflowRun attempt(WorkflowRuns.Attempt attempt) {
    WorkflowRuns.Runs runs = attempt.run();
    WorkflowRun run = runs.runs().getFirst();
    return run(
        run,
        attempt.archived(),
        repos.minimal(runs.visible(), runs.defaultBranch(), runs.authenticated()),
        runs.headCommits().get(run.getHeadSha()));
  }

  /**
   * A run as of its latest attempt, or as of an earlier one ({@code archived}): that attempt's
   * number, conclusion, start, end and who started it.
   */
  private eu.vnagy.hubstitute.core.github.model.WorkflowRun run(
      WorkflowRun run,
      WorkflowRunAttempt archived,
      MinimalRepository repository,
      WorkflowRuns.HeadCommit commit) {
    String url = runUrl(run);
    var actor = users.nonNullSimpleUser(run.getActor());
    int attempt = archived == null ? run.getRunAttempt() : archived.getRunAttempt();
    Instant started = archived == null ? run.getRunStartedAt() : archived.getRunStartedAt();
    return new eu.vnagy.hubstitute.core.github.model.WorkflowRun(
        run.getId(),
        run.getName(),
        NodeIds.of("WorkflowRun", run.getId()),
        // hubstitute has no check suites; the run stands in for its own.
        run.getId(),
        NodeIds.of("CheckSuite", run.getId()),
        run.getHeadBranch(),
        run.getHeadSha(),
        run.getWorkflow().getPath(),
        run.getRunNumber(),
        attempt,
        List.of(),
        run.getEvent(),
        archived == null ? run.getStatus() : WorkflowRun.COMPLETED,
        archived == null ? run.getConclusion() : archived.getConclusion(),
        Math.toIntExact(run.getWorkflow().getId()),
        url,
        repoHtml(run.getRepository()) + "/actions/runs/" + run.getId(),
        pullRequests(run),
        timestamp(run.getCreatedAt()),
        timestamp(archived == null ? run.getUpdatedAt() : archived.getCompletedAt()),
        actor,
        users.nonNullSimpleUser(
            archived == null ? run.getTriggeringActor() : archived.getTriggeringActor()),
        timestamp(started == null ? run.getCreatedAt() : started),
        url + "/jobs",
        url + "/logs",
        urls.api("/repos/" + run.getRepository().getFullName() + "/check-suites/" + run.getId()),
        url + "/artifacts",
        url + "/cancel",
        url + "/rerun",
        attempt > 1 ? url + "/attempts/" + (attempt - 1) : null,
        workflowUrl(run.getWorkflow()),
        commit == null ? null : headCommit(commit),
        repository,
        repository,
        Math.toIntExact(run.getRepository().getId()),
        run.getDisplayTitle());
  }

  /** A {@code pull_request} run's pull request, with its branches as they were last seen. */
  private List<PullRequestMinimal> pullRequests(WorkflowRun run) {
    PullRequest pr = run.getPullRequest();
    if (pr == null) {
      return List.of();
    }
    Repo repo = run.getRepository();
    PullRequestMinimalHeadRepo repository =
        new PullRequestMinimalHeadRepo(
            repo.getId(), urls.api("/repos/" + repo.getFullName()), repo.getName());
    return List.of(
        new PullRequestMinimal(
            pr.getId(),
            pr.getIssue().getNumber(),
            urls.api("/repos/" + repo.getFullName() + "/pulls/" + pr.getIssue().getNumber()),
            new PullRequestMinimalHead(pr.getHeadRef(), pr.getHeadSha(), repository),
            new PullRequestMinimalHead(pr.getBaseRef(), pr.getBaseSha(), repository)));
  }

  private static NullableSimpleCommit headCommit(WorkflowRuns.HeadCommit c) {
    return new NullableSimpleCommit(
        c.sha(),
        c.treeSha(),
        c.message(),
        timestamp(c.timestamp()),
        new NullableSimpleCommitAuthor(c.authorName(), c.authorEmail()),
        new NullableSimpleCommitCommitter(c.committerName(), c.committerEmail()));
  }

  /**
   * A job. hubstitute has no runners: the executor stands in for one, as runner {@code 0} named
   * {@code hubstitute}.
   */
  public Job job(WorkflowJob job) {
    WorkflowRun run = job.getRun();
    String repository = "/repos/" + run.getRepository().getFullName();
    return new Job(
        job.getId(),
        run.getId(),
        runUrl(run),
        job.getRunAttempt(),
        NodeIds.of("CheckRun", job.getId()),
        run.getHeadSha(),
        urls.api(repository + "/actions/jobs/" + job.getId()),
        repoHtml(run.getRepository()) + "/actions/runs/" + run.getId() + "/job/" + job.getId(),
        Job.StatusEnum.fromValue(job.getStatus()),
        job.getConclusion() == null ? null : Job.ConclusionEnum.fromValue(job.getConclusion()),
        timestamp(job.getCreatedAt()),
        timestamp(job.getStartedAt()),
        job.getCompletedAt() == null ? null : timestamp(job.getCompletedAt()),
        job.getName(),
        job.getSteps().stream().map(ActionsRepresentations::step).toList(),
        urls.api(repository + "/check-runs/" + job.getId()),
        List.of(),
        0,
        "hubstitute",
        0,
        "hubstitute",
        run.getName(),
        run.getHeadBranch());
  }

  private static JobStepsInner step(WorkflowStep step) {
    return new JobStepsInner(
        JobStepsInner.StatusEnum.fromValue(step.getStatus()),
        step.getConclusion(),
        step.getName(),
        step.getNumber(),
        time(step.getStartedAt()),
        time(step.getCompletedAt()));
  }

  public WorkflowDispatchResponse dispatched(WorkflowRun run) {
    return new WorkflowDispatchResponse(
        run.getId(),
        URI.create(runUrl(run)),
        URI.create(repoHtml(run.getRepository()) + "/actions/runs/" + run.getId()));
  }

  /** Where a job's log is downloaded from: no credentials needed, as GitHub's signed URLs. */
  public URI logUrl(WorkflowJob job) {
    return urls.apiUri("/_hubstitute/logs/" + job.getId() + "/" + job.getLogToken());
  }

  private static java.time.OffsetDateTime time(Instant instant) {
    return instant == null ? null : timestamp(instant);
  }

  private String runUrl(WorkflowRun run) {
    return urls.api("/repos/" + run.getRepository().getFullName() + "/actions/runs/" + run.getId());
  }

  private String workflowUrl(Workflow workflow) {
    return urls.api(
        "/repos/"
            + workflow.getRepository().getFullName()
            + "/actions/workflows/"
            + workflow.getId());
  }

  private String repoHtml(Repo repo) {
    return urls.htmlUri("/" + repo.getFullName()).toString();
  }
}
