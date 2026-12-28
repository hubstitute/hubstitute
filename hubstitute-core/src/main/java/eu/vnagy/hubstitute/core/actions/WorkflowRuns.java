package eu.vnagy.hubstitute.core.actions;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.account.AccountRepository;
import eu.vnagy.hubstitute.core.account.UserRepresentations;
import eu.vnagy.hubstitute.core.actions.executor.Executor;
import eu.vnagy.hubstitute.core.actions.executor.RunRequest;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.config.HubstituteProperties;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.issue.Issue;
import eu.vnagy.hubstitute.core.issue.IssueRepository;
import eu.vnagy.hubstitute.core.pull.PullRequest;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.RepoPermission;
import eu.vnagy.hubstitute.core.repo.RepoRepresentations;
import eu.vnagy.hubstitute.core.repo.Repos;
import eu.vnagy.hubstitute.core.token.Tokens;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Workflow runs: dispatching, listing, cancelling, and their jobs and logs.
 *
 * <p>A dispatched run is {@code queued}. Once it's committed, it goes to the executor, if there is
 * one, with a {@code GITHUB_TOKEN} minted for it; the executor then drives it through {@link
 * RunProgress}. Reading takes read access to the repository, dispatching and cancelling push
 * access.
 *
 * <p>While Actions is disabled for a repository, events start no runs: {@link #trigger} and {@link
 * #triggerAt}, which every event goes through, drop them, so enabling Actions again doesn't start
 * runs for what happened meanwhile. Dispatching and re-running are refused. Runs that exist go on
 * as they would, and may still be cancelled.
 */
@Service
public class WorkflowRuns {

  private static final String RUN = "WorkflowRun";

  private static final int MAX_INPUTS = 25;

  /** The statuses and conclusions {@code status} filters on, as GitHub documents them. */
  private static final Set<String> STATUSES =
      Set.of(
          "completed",
          "action_required",
          "cancelled",
          "failure",
          "neutral",
          "skipped",
          "stale",
          "success",
          "timed_out",
          "in_progress",
          "queued",
          "requested",
          "waiting",
          "pending");

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final Repos repos;
  private final Workflows workflows;
  private final WorkflowRepository rows;
  private final AccountRepository accounts;
  private final GitStorage storage;
  private final Tokens tokens;
  private final RunProgress progress;
  private final ExecutorRegistry executors;
  private final HubstituteProperties properties;
  private final RepoRepresentations repoRepresentations;
  private final UserRepresentations users;
  private final JsonMapper jsonMapper;
  private final IssueRepository issues;

  public WorkflowRuns(
      Repos repos,
      Workflows workflows,
      WorkflowRepository rows,
      AccountRepository accounts,
      GitStorage storage,
      Tokens tokens,
      RunProgress progress,
      ExecutorRegistry executors,
      HubstituteProperties properties,
      RepoRepresentations repoRepresentations,
      UserRepresentations users,
      JsonMapper jsonMapper,
      IssueRepository issues) {
    this.repos = repos;
    this.workflows = workflows;
    this.rows = rows;
    this.accounts = accounts;
    this.storage = storage;
    this.tokens = tokens;
    this.progress = progress;
    this.executors = executors;
    this.properties = properties;
    this.repoRepresentations = repoRepresentations;
    this.users = users;
    this.jsonMapper = jsonMapper;
    this.issues = issues;
  }

  /** A run's head commit, as {@code head_commit} has it. */
  public record HeadCommit(
      String sha,
      String treeSha,
      String message,
      Instant timestamp,
      String authorName,
      String authorEmail,
      String committerName,
      String committerEmail) {}

  /**
   * Runs, with what their representation needs.
   *
   * @param headCommits by sha; a run whose commit is gone has none
   */
  public record Runs(
      Repos.Visible visible,
      String defaultBranch,
      boolean authenticated,
      List<WorkflowRun> runs,
      Map<String, HeadCommit> headCommits) {}

  /** What {@code GET …/runs} asks for, as given; {@code null} where absent. */
  public record RunQuery(
      String actor,
      String branch,
      String event,
      String status,
      String created,
      String headSha,
      String checkSuiteId) {}

  /**
   * {@code actions/create-workflow-dispatch}: a run of the workflow file as the ref has it, with
   * the inputs it declares (their defaults where not given).
   */
  @Transactional
  public WorkflowRun dispatch(
      String owner, String name, String workflowId, AuthenticatedAccount caller, JsonNode body) {
    Repos.Visible visible = repos.requireWrite(owner, name, caller);
    Repo repo = visible.repo();
    ActionsPermissions.requireEnabled(repo);
    Workflow workflow = workflows.get(repo, workflowId).workflow();
    if (body == null || !body.isObject()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Problems parsing JSON");
    }
    JsonNode refNode = body.path("ref");
    if (refNode.isMissingNode() || refNode.isNull()) {
      throw ApiException.validationFailed(FieldError.missing(RUN, "ref"));
    }
    if (!refNode.isString()) {
      throw ApiException.validationFailed(FieldError.invalid(RUN, "ref"));
    }
    RunHead head = head(repo, refNode.stringValue());
    String content =
        workflows.files(repo.getId(), head.sha()).orElseThrow().get(workflow.getPath());
    if (content == null) {
      throw ApiException.notFound();
    }
    WorkflowFile file = WorkflowFile.parse(workflow.getPath(), content);
    if (!file.dispatchable()) {
      throw ApiException.unprocessable("Workflow does not have 'workflow_dispatch' trigger");
    }
    Map<String, String> inputs = inputs(file, body.path("inputs"));
    Account actor =
        accounts.findById(caller.id()).orElseThrow(ApiException::requiresAuthentication);
    ObjectNode payload = JSON.createObjectNode();
    payload.set("inputs", JSON.valueToTree(inputs));
    payload.put("ref", head.ref());
    payload.put("workflow", workflow.getPath());
    return create(
        workflow, file, content, WorkflowFile.DISPATCH, head, actor, inputs, payload, null);
  }

  /**
   * Starts the runs an event triggers: of the workflows on the default branch's latest commit whose
   * {@code on} has the event and its activity type ({@code action}). Events whose workflows' {@code
   * types} default to some types only name them in {@code defaultTypes}; {@code null} stands for
   * all.
   *
   * @param payload the event's webhook payload, without {@code repository} and {@code sender}
   */
  @Transactional
  public List<WorkflowRun> trigger(
      Repo repo,
      String event,
      String action,
      Collection<String> defaultTypes,
      long actorId,
      ObjectNode payload) {
    Optional<RunHead> head = defaultHead(repo);
    if (head.isEmpty() || !repo.isActionsEnabled()) {
      return List.of();
    }
    Map<String, String> files = workflows.files(repo.getId(), head.get().sha()).orElseThrow();
    Account actor = accounts.findById(actorId).orElseThrow();
    List<WorkflowRun> runs = new ArrayList<>();
    for (Workflows.Known known : workflows.all(repo)) {
      String content = files.get(known.workflow().getPath());
      if (content == null) {
        continue;
      }
      WorkflowFile file = WorkflowFile.parse(known.workflow().getPath(), content);
      if (file.triggeredBy(event, action, defaultTypes)) {
        runs.add(
            create(
                known.workflow(),
                file,
                content,
                event,
                head.get(),
                actor,
                Map.of(),
                payload.deepCopy(),
                null));
      }
    }
    return runs;
  }

  /**
   * Starts the runs an event at a commit triggers ({@code push}, {@code pull_request}): of the
   * workflow files at {@code head.sha()}, not the default branch's, whose {@code on} has the event
   * and its activity type, and whose event configuration {@code filter} accepts ({@code branches},
   * {@code paths}, …). A file the repository had no workflow for yet becomes one.
   *
   * @param payload the event's webhook payload, without {@code repository} and {@code sender}
   * @param pullRequest a {@code pull_request} run's pull request; {@code null} otherwise
   */
  @Transactional
  public List<WorkflowRun> triggerAt(
      Repo repo,
      String event,
      String action,
      Collection<String> defaultTypes,
      long actorId,
      ObjectNode payload,
      RunHead head,
      Predicate<Map<?, ?>> filter,
      PullRequest pullRequest) {
    if (!repo.isActionsEnabled()) {
      return List.of();
    }
    Map<String, String> files =
        new java.util.TreeMap<>(workflows.files(repo.getId(), head.sha()).orElse(Map.of()));
    Account actor = accounts.findById(actorId).orElseThrow();
    List<WorkflowRun> runs = new ArrayList<>();
    files.forEach((path, content) -> {
      WorkflowFile file = WorkflowFile.parse(path, content);
      if (file.triggeredBy(event, action, defaultTypes) && filter.test(file.on().get(event))) {
        runs.add(
            create(
                workflows.ensure(repo, path),
                file,
                content,
                event,
                head,
                actor,
                Map.of(),
                payload.deepCopy(),
                pullRequest));
      }
    });
    return runs;
  }

  /** A new {@code queued} run, handed to the executor (if any) once it's committed. */
  private WorkflowRun create(
      Workflow workflow,
      WorkflowFile file,
      String content,
      String event,
      RunHead head,
      Account actor,
      Map<String, String> inputs,
      ObjectNode payload,
      PullRequest pullRequest) {
    Repo repo = workflow.getRepository();
    payload.set(
        "repository",
        jsonMapper.valueToTree(
            repoRepresentations.repository(
                new Repos.Visible(repo, RepoPermission.READ),
                storage.defaultBranch(repo.getId()),
                false)));
    payload.set("sender", jsonMapper.valueToTree(users.simpleUser(actor)));
    int runNumber = rows.nextRunNumber(workflow.getId());
    WorkflowRun run =
        new WorkflowRun(
            workflow,
            runNumber,
            file.name(),
            displayTitle(file, event, head, actor, runNumber, inputs, payload),
            event,
            head.branch(),
            head.headSha(),
            actor,
            JSON.writeValueAsString(inputs),
            jsonMapper.writeValueAsString(payload));
    run.setPullRequest(pullRequest);
    run.setIssueNumber(WorkflowRun.issueNumber(payload));
    run.setRefAndSha(head.ref(), head.sha());
    rows.save(run);
    long runId = run.getId();
    executors
        .executor()
        .ifPresent(executor ->
            TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                  @Override
                  public void afterCommit() {
                    handOver(executor, runId, content, head.ref(), head.sha());
                  }
                }));
    return run;
  }

  /**
   * The run's title: its {@code run-name}, evaluated with the {@code github} and {@code inputs}
   * contexts, or, without one or if it doesn't evaluate, the event's default: the issue's title for
   * issue events, the workflow's name otherwise.
   */
  private String displayTitle(
      WorkflowFile file,
      String event,
      RunHead head,
      Account actor,
      int runNumber,
      Map<String, String> inputs,
      ObjectNode payload) {
    JsonNode issue = payload.path("issue").path("title");
    String fallback = issue.isString() ? issue.stringValue() : file.name();
    if (file.runName() == null) {
      return fallback;
    }
    ObjectNode github = JSON.createObjectNode();
    github.put("event_name", event);
    github.set("event", payload);
    github.put("actor", actor.getLogin());
    github.put("actor_id", String.valueOf(actor.getId()));
    github.put("triggering_actor", actor.getLogin());
    github.put("repository", payload.path("repository").path("full_name").asString());
    github.put("repository_id", payload.path("repository").path("id").asString());
    github.put(
        "repository_owner", payload.path("repository").path("owner").path("login").asString());
    github.put("ref", head.ref());
    github.put("ref_name", org.eclipse.jgit.lib.Repository.shortenRefName(head.ref()));
    github.put("ref_type", head.ref().startsWith(Constants.R_TAGS) ? "tag" : "branch");
    github.put("sha", head.sha());
    github.put("workflow", file.name());
    github.put("run_number", String.valueOf(runNumber));
    github.put("run_attempt", "1");
    github.put("server_url", properties.externalUrl().toString());
    try {
      String title =
          Expressions.interpolate(
              file.runName(), Map.of("github", github, "inputs", JSON.valueToTree(inputs)));
      return title.isBlank() ? fallback : title;
    } catch (Expressions.InvalidExpression e) {
      return fallback;
    }
  }

  /** The default branch and where it points; empty for a repository without commits. */
  private Optional<RunHead> defaultHead(Repo repo) {
    return storage.with(
        repo.getId(),
        repository -> {
          Ref ref = repository.exactRef(Constants.HEAD);
          if (ref == null || ref.getObjectId() == null) {
            return Optional.empty();
          }
          String name = ref.getTarget().getName();
          return Optional.of(
              new RunHead(
                  name,
                  org.eclipse.jgit.lib.Repository.shortenRefName(name),
                  ref.getObjectId().name()));
        });
  }

  /** Gives a committed run to the executor, with a new {@code GITHUB_TOKEN}. */
  private void handOver(Executor executor, long runId, String workflow, String ref, String sha) {
    RunRequest request = progress.prepare(runId, workflow, ref, sha, properties.externalUrl());
    if (request != null) {
      executor.start(request, RunProgress.listener(runId, progress));
    }
  }

  /**
   * {@code actions/list-workflow-runs-for-repo} and, with a workflow, {@code list-workflow-runs}.
   */
  @Transactional
  public Runs list(
      String owner, String name, String workflowId, AuthenticatedAccount caller, RunQuery q) {
    Repos.Visible visible = repos.get(owner, name, caller);
    Repo repo = visible.repo();
    Workflow workflow = workflowId == null ? null : workflows.get(repo, workflowId).workflow();
    if (q.status() != null && !STATUSES.contains(q.status())) {
      throw ApiException.validationFailed(FieldError.invalid(RUN, "status"));
    }
    if (q.checkSuiteId() != null) {
      // hubstitute has no check suites.
      return runs(visible, caller, List.of());
    }
    Long actorId = null;
    if (q.actor() != null) {
      Optional<Account> actor = accounts.findUser(q.actor());
      if (actor.isEmpty()) {
        return runs(visible, caller, List.of());
      }
      actorId = actor.get().getId();
    }
    Instant[] created = created(q.created());
    return runs(
        visible,
        caller,
        rows.runs(
            repo,
            new WorkflowRepository.RunFilter(
                workflow,
                actorId,
                q.branch(),
                q.event(),
                q.status(),
                q.headSha(),
                created[0],
                created[1])));
  }

  /**
   * The runs an issue's or pull request's events triggered, newest first: for the web UI's issue
   * page, as GitHub's API can't tell. Takes read access to the repository.
   */
  @Transactional(readOnly = true)
  public Runs ofIssue(String owner, String name, String number, AuthenticatedAccount caller) {
    Repos.Visible visible = repos.get(owner, name, caller);
    Issue issue =
        id(number)
            .filter(n -> n > 0 && n <= Integer.MAX_VALUE)
            .flatMap(n -> issues.find(visible.repo(), n.intValue()))
            .orElseThrow(ApiException::notFound);
    return runs(visible, caller, rows.runsOfIssue(visible.repo(), issue.getNumber()));
  }

  /** A run, as {@link Runs} of one. */
  @Transactional(readOnly = true)
  public Runs get(String owner, String name, String runId, AuthenticatedAccount caller) {
    Repos.Visible visible = repos.get(owner, name, caller);
    return runs(visible, caller, List.of(run(visible.repo(), runId)));
  }

  private Runs runs(Repos.Visible visible, AuthenticatedAccount caller, List<WorkflowRun> runs) {
    long id = visible.repo().getId();
    Map<String, HeadCommit> commits = new LinkedHashMap<>();
    storage.with(
        id,
        repository -> {
          try (RevWalk walk = new RevWalk(repository)) {
            for (WorkflowRun run : runs) {
              if (commits.containsKey(run.getHeadSha())) {
                continue;
              }
              try {
                RevCommit c = walk.parseCommit(ObjectId.fromString(run.getHeadSha()));
                commits.put(
                    run.getHeadSha(),
                    new HeadCommit(
                        c.name(),
                        c.getTree().name(),
                        c.getFullMessage(),
                        c.getCommitterIdent().getWhenAsInstant(),
                        c.getAuthorIdent().getName(),
                        c.getAuthorIdent().getEmailAddress(),
                        c.getCommitterIdent().getName(),
                        c.getCommitterIdent().getEmailAddress()));
              } catch (org.eclipse.jgit.errors.MissingObjectException gone) {
                // Garbage collected: the run has no head commit any more.
              }
            }
          }
          return null;
        });
    return new Runs(visible, storage.defaultBranch(id), caller != null, runs, commits);
  }

  /**
   * {@code actions/cancel-workflow-run}: forwarded to the executor, which ends the run {@code
   * cancelled}. A run no executor has is cancelled right away.
   */
  @Transactional
  public void cancel(String owner, String name, String runId, AuthenticatedAccount caller) {
    WorkflowRun run = run(repos.requireWrite(owner, name, caller).repo(), runId);
    if (run.isCompleted()) {
      throw ApiException.conflict("Cannot cancel a workflow run that is completed.");
    }
    run.requestCancel();
    Optional<Executor> executor = executors.executor();
    if (executor.isEmpty()) {
      progress.complete(run, "cancelled");
      return;
    }
    rows.save(run);
    long id = run.getId();
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            executor.get().cancel(id);
          }
        });
  }

  /**
   * {@code actions/re-run-workflow}: the run's next attempt, with the event, ref, commit and
   * workflow file of its first, and the secrets and variables of now. The attempt that ended is
   * kept. Only a completed run can be re-run.
   */
  @Transactional
  public void rerun(String owner, String name, String runId, AuthenticatedAccount caller) {
    Repo repo = repos.requireWrite(owner, name, caller).repo();
    WorkflowRun run = run(repo, runId);
    ActionsPermissions.requireEnabled(repo);
    if (!run.isCompleted()) {
      throw new ApiException(HttpStatus.FORBIDDEN, "This workflow run is not completed.");
    }
    Account by = accounts.findById(caller.id()).orElseThrow(ApiException::requiresAuthentication);
    String path = run.getWorkflow().getPath();
    String content =
        workflows
            .files(run.getRepository().getId(), run.getSha())
            .map(files -> files.get(path))
            .orElseThrow(() -> ApiException.unprocessable("The run's workflow file is gone."));
    rows.save(new WorkflowRunAttempt(run));
    run.rerun(by);
    rows.save(run);
    long id = run.getId();
    String ref = run.getRef();
    String sha = run.getSha();
    executors
        .executor()
        .ifPresent(executor ->
            TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                  @Override
                  public void afterCommit() {
                    handOver(executor, id, content, ref, sha);
                  }
                }));
  }

  /**
   * An attempt of a run: the run itself for its latest, or an earlier one as it ended ({@code
   * archived}).
   */
  public record Attempt(Runs run, WorkflowRunAttempt archived) {}

  /** {@code actions/get-workflow-run-attempt} */
  @Transactional(readOnly = true)
  public Attempt attempt(
      String owner, String name, String runId, String attempt, AuthenticatedAccount caller) {
    Repos.Visible visible = repos.get(owner, name, caller);
    WorkflowRun run = run(visible.repo(), runId);
    int number = attemptNumber(run, attempt);
    Runs runs = runs(visible, caller, List.of(run));
    if (number == run.getRunAttempt()) {
      return new Attempt(runs, null);
    }
    return new Attempt(runs, rows.attempt(run, number).orElseThrow(ApiException::notFound));
  }

  /**
   * The jobs of the run's latest attempt ({@code actions/list-jobs-for-workflow-run}), or of all
   * its attempts.
   */
  @Transactional(readOnly = true)
  public List<WorkflowJob> jobs(
      String owner, String name, String runId, boolean all, AuthenticatedAccount caller) {
    WorkflowRun run = run(repos.get(owner, name, caller).repo(), runId);
    return all ? rows.allJobs(run) : rows.jobs(run);
  }

  /** {@code actions/list-jobs-for-workflow-run-attempt} */
  @Transactional(readOnly = true)
  public List<WorkflowJob> attemptJobs(
      String owner, String name, String runId, String attempt, AuthenticatedAccount caller) {
    WorkflowRun run = run(repos.get(owner, name, caller).repo(), runId);
    return rows.jobs(run, attemptNumber(run, attempt));
  }

  /** An attempt the run has had: from 1 to its latest. */
  private static int attemptNumber(WorkflowRun run, String attempt) {
    return id(attempt)
        .filter(n -> n >= 1 && n <= run.getRunAttempt())
        .map(Long::intValue)
        .orElseThrow(ApiException::notFound);
  }

  @Transactional(readOnly = true)
  public WorkflowJob job(String owner, String name, String jobId, AuthenticatedAccount caller) {
    Repo repo = repos.get(owner, name, caller).repo();
    return id(jobId).flatMap(id -> rows.job(repo, id)).orElseThrow(ApiException::notFound);
  }

  /** A job's log, for the URL {@code …/jobs/{id}/logs} redirects to. */
  @Transactional(readOnly = true)
  public Optional<String> log(long jobId, String token) {
    return rows.log(jobId, token);
  }

  /** The branch or tag a dispatch names, and where it points. */
  /**
   * What a run is for.
   *
   * @param ref the full ref: {@code GITHUB_REF}
   * @param branch the run's {@code head_branch}: the branch's or tag's short name, or a pull
   *     request's head branch
   * @param headSha the run's {@code head_sha}: the commit pushed or dispatched, or a pull request's
   *     head
   * @param sha the commit the run runs, {@code GITHUB_SHA}: {@code headSha}, or a pull request's
   *     merge commit
   */
  public record RunHead(String ref, String branch, String headSha, String sha) {

    public RunHead(String ref, String branch, String sha) {
      this(ref, branch, sha, sha);
    }
  }

  private RunHead head(Repo repo, String given) {
    return storage.with(
        repo.getId(),
        repository -> {
          for (String candidate :
              List.of(given, Constants.R_HEADS + given, Constants.R_TAGS + given)) {
            if (!candidate.startsWith(Constants.R_REFS)) {
              continue;
            }
            Ref ref = repository.exactRef(candidate);
            if (ref != null) {
              try (RevWalk walk = new RevWalk(repository)) {
                ObjectId commit = walk.parseCommit(ref.getObjectId()).getId();
                String shortName = org.eclipse.jgit.lib.Repository.shortenRefName(candidate);
                return new RunHead(candidate, shortName, commit.name());
              } catch (org.eclipse.jgit.errors.IncorrectObjectTypeException e) {
                break;
              }
            }
          }
          throw ApiException.unprocessable("No ref found for: " + given);
        });
  }

  /** The inputs: declared ones only, required ones given, defaults filled in. */
  private static Map<String, String> inputs(WorkflowFile file, JsonNode given) {
    Map<String, String> inputs = new LinkedHashMap<>();
    if (!given.isMissingNode() && !given.isNull()) {
      if (!given.isObject() || given.size() > MAX_INPUTS) {
        throw ApiException.validationFailed(FieldError.invalid(RUN, "inputs"));
      }
      List<String> unexpected =
          given.propertyNames().stream().filter(n -> !file.inputs().containsKey(n)).toList();
      if (!unexpected.isEmpty()) {
        throw ApiException.unprocessable(
            "Unexpected inputs provided: "
                + unexpected.stream()
                    .map(n -> "\"" + n + "\"")
                    .collect(Collectors.joining(", ", "[", "]")));
      }
      for (Map.Entry<String, JsonNode> entry : given.properties()) {
        JsonNode value = entry.getValue();
        if (!value.isValueNode() || value.isNull()) {
          throw ApiException.validationFailed(FieldError.invalid(RUN, "inputs"));
        }
        inputs.put(entry.getKey(), value.asString());
      }
    }
    for (Map.Entry<String, WorkflowFile.Input> declared : file.inputs().entrySet()) {
      if (!inputs.containsKey(declared.getKey())) {
        if (declared.getValue().required() && declared.getValue().defaultValue() == null) {
          throw ApiException.unprocessable(
              "Required input '" + declared.getKey() + "' not provided");
        }
        if (declared.getValue().defaultValue() != null) {
          inputs.put(declared.getKey(), declared.getValue().defaultValue());
        }
      }
    }
    return inputs;
  }

  /**
   * GitHub's {@code created} filter: a date or date-time, with {@code >}, {@code >=}, {@code <} or
   * {@code <=}, or a range {@code from..to} ({@code *} for open). A date stands for its whole day
   * (UTC). Returns {@code [from, to)}, {@code null} for open ends.
   */
  static Instant[] created(String created) {
    if (created == null) {
      return new Instant[2];
    }
    try {
      int range = created.indexOf("..");
      if (range >= 0) {
        String from = created.substring(0, range);
        String to = created.substring(range + 2);
        return new Instant[] {
          from.equals("*") ? null : start(from), to.equals("*") ? null : end(to)
        };
      }
      if (created.startsWith(">=")) {
        return new Instant[] {start(created.substring(2)), null};
      }
      if (created.startsWith(">")) {
        return new Instant[] {end(created.substring(1)), null};
      }
      if (created.startsWith("<=")) {
        return new Instant[] {null, end(created.substring(2))};
      }
      if (created.startsWith("<")) {
        return new Instant[] {null, start(created.substring(1))};
      }
      return new Instant[] {start(created), end(created)};
    } catch (DateTimeParseException e) {
      throw ApiException.validationFailed(FieldError.invalid(RUN, "created"));
    }
  }

  /** The first instant a date or date-time stands for. */
  private static Instant start(String value) {
    if (value.contains("T")) {
      return OffsetDateTime.parse(value).toInstant();
    }
    return LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant();
  }

  /** The first instant after what a date or date-time stands for. */
  private static Instant end(String value) {
    if (value.contains("T")) {
      return OffsetDateTime.parse(value).toInstant().plus(1, ChronoUnit.NANOS);
    }
    return LocalDate.parse(value).plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
  }

  private WorkflowRun run(Repo repo, String runId) {
    return id(runId).flatMap(id -> rows.run(repo, id)).orElseThrow(ApiException::notFound);
  }

  private static Optional<Long> id(String id) {
    try {
      return Optional.of(Long.parseLong(id));
    } catch (NumberFormatException e) {
      return Optional.empty();
    }
  }

  /** The inputs of a run, as stored. */
  static Map<String, String> inputs(WorkflowRun run) {
    Map<String, String> inputs = new LinkedHashMap<>();
    JSON.readTree(run.getInputs())
        .properties()
        .forEach(e -> inputs.put(e.getKey(), e.getValue().asString()));
    return inputs;
  }

  /** Mints the token and builds the request; in {@link RunProgress}, which has the transaction. */
  static RunRequest request(
      WorkflowRun run,
      String workflow,
      String ref,
      String sha,
      String token,
      java.net.URI server,
      Map<String, String> secrets,
      Map<String, String> variables) {
    String base = server.toString().replaceAll("/+$", "");
    return new RunRequest(
        run.getId(),
        run.getRunNumber(),
        run.getRunAttempt(),
        run.getRepository().getId(),
        run.getRepository().getFullName(),
        run.getWorkflow().getPath(),
        workflow,
        run.getEvent(),
        run.getEventPayload() == null ? "{}" : run.getEventPayload(),
        ref,
        run.getHeadSha(),
        sha,
        inputs(run),
        run.getActor().getLogin(),
        token,
        java.net.URI.create(base),
        java.net.URI.create(base),
        secrets,
        variables);
  }
}
