package eu.vnagy.hubstitute.core.actions;

import eu.vnagy.hubstitute.core.repo.Repo;
import io.ebean.Database;
import io.ebean.ExpressionList;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@org.springframework.stereotype.Repository
public class WorkflowRepository {

  /** A job's fields, without its log. */
  private static final String JOB_FIELDS =
      "id, runAttempt, jobKey, name, status, conclusion, startedAt, completedAt, logToken,"
          + " createdAt";

  private final Database database;

  public WorkflowRepository(Database database) {
    this.database = database;
  }

  /** A repository's workflows, by ID. */
  public List<Workflow> workflows(Repo repo) {
    return database.find(Workflow.class).where().eq("repository", repo).orderBy("id").findList();
  }

  public void save(Workflow workflow) {
    database.save(workflow);
  }

  /** Counts the workflow's run number up, as {@code RepoRepository#nextIssueNumber} does. */
  public int nextRunNumber(long workflowId) {
    database
        .update(Workflow.class)
        .setRaw("lastRunNumber = lastRunNumber + 1")
        .where()
        .idEq(workflowId)
        .update();
    return database
        .find(Workflow.class)
        .select("lastRunNumber")
        .where()
        .idEq(workflowId)
        .<Integer>findSingleAttribute();
  }

  /**
   * What {@code GET …/actions/runs} filters on; {@code null} for no filter.
   *
   * @param status a status or a conclusion, as GitHub's filter takes either
   */
  public record RunFilter(
      Workflow workflow,
      Long actorId,
      String branch,
      String event,
      String status,
      String headSha,
      Instant createdFrom,
      Instant createdTo) {}

  /** The repository's runs that pass the filter, newest first. */
  public List<WorkflowRun> runs(Repo repo, RunFilter filter) {
    ExpressionList<WorkflowRun> query =
        database.find(WorkflowRun.class).fetch("workflow").where().eq("repository", repo);
    if (filter.workflow() != null) {
      query.eq("workflow", filter.workflow());
    }
    if (filter.actorId() != null) {
      query.eq("actor.id", filter.actorId());
    }
    if (filter.branch() != null) {
      query.eq("headBranch", filter.branch());
    }
    if (filter.event() != null) {
      query.eq("event", filter.event());
    }
    if (filter.status() != null) {
      query.or().eq("status", filter.status()).eq("conclusion", filter.status()).endOr();
    }
    if (filter.headSha() != null) {
      query.eq("headSha", filter.headSha());
    }
    if (filter.createdFrom() != null) {
      query.ge("createdAt", filter.createdFrom());
    }
    if (filter.createdTo() != null) {
      query.lt("createdAt", filter.createdTo());
    }
    return query.orderBy("id desc").findList();
  }

  /** The runs an issue's or pull request's events triggered, newest first. */
  public List<WorkflowRun> runsOfIssue(Repo repo, int number) {
    return database
        .find(WorkflowRun.class)
        .fetch("workflow")
        .where()
        .eq("repository", repo)
        .eq("issueNumber", number)
        .orderBy("id desc")
        .findList();
  }

  public Optional<WorkflowRun> run(Repo repo, long id) {
    return database
        .find(WorkflowRun.class)
        .fetch("workflow")
        .where()
        .idEq(id)
        .eq("repository", repo)
        .findOneOrEmpty();
  }

  public Optional<WorkflowRun> run(long id) {
    return database.find(WorkflowRun.class).fetch("workflow").where().idEq(id).findOneOrEmpty();
  }

  public void save(WorkflowRun run) {
    database.save(run);
  }

  /** The jobs of the run's latest attempt, in the order they started, with their steps. */
  public List<WorkflowJob> jobs(WorkflowRun run) {
    return jobs(run, run.getRunAttempt());
  }

  /** The jobs of one of the run's attempts, in the order they started, with their steps. */
  public List<WorkflowJob> jobs(WorkflowRun run, int attempt) {
    return database
        .find(WorkflowJob.class)
        .select(JOB_FIELDS)
        .fetch("steps")
        .where()
        .eq("run", run)
        .eq("runAttempt", attempt)
        .orderBy("id")
        .findList();
  }

  /** The jobs of all the run's attempts, oldest first. */
  public List<WorkflowJob> allJobs(WorkflowRun run) {
    return database
        .find(WorkflowJob.class)
        .select(JOB_FIELDS)
        .fetch("steps")
        .where()
        .eq("run", run)
        .orderBy("id")
        .findList();
  }

  public Optional<WorkflowJob> job(Repo repo, long id) {
    return database
        .find(WorkflowJob.class)
        .select(JOB_FIELDS)
        .fetch("run")
        .fetch("steps")
        .where()
        .idEq(id)
        .eq("run.repository", repo)
        .findOneOrEmpty();
  }

  /** A job of the run's latest attempt. */
  public Optional<WorkflowJob> job(WorkflowRun run, String key) {
    return database
        .find(WorkflowJob.class)
        .select(JOB_FIELDS)
        .fetch("steps")
        .where()
        .eq("run", run)
        .eq("runAttempt", run.getRunAttempt())
        .eq("jobKey", key)
        .findOneOrEmpty();
  }

  public void save(WorkflowRunAttempt attempt) {
    database.save(attempt);
  }

  /** An earlier attempt of the run, as it ended. */
  public Optional<WorkflowRunAttempt> attempt(WorkflowRun run, int attempt) {
    return database
        .find(WorkflowRunAttempt.class)
        .fetch("triggeringActor")
        .where()
        .eq("run", run)
        .eq("runAttempt", attempt)
        .findOneOrEmpty();
  }

  public void save(WorkflowJob job) {
    database.save(job);
  }

  public void save(WorkflowStep step) {
    database.save(step);
  }

  /** Appends to a job's log, with an update query: the log is never loaded to change it. */
  public void appendLog(WorkflowJob job, String text) {
    database
        .update(WorkflowJob.class)
        .setRaw("log = concat(coalesce(log, ''), ?)", text)
        .where()
        .idEq(job.getId())
        .update();
  }

  /** A job's log, if the token is the job's. */
  public Optional<String> log(long jobId, String logToken) {
    return database
        .find(WorkflowJob.class)
        .select("log")
        .where()
        .idEq(jobId)
        .eq("logToken", logToken)
        .findOneOrEmpty()
        .map(job -> job.log());
  }
}
