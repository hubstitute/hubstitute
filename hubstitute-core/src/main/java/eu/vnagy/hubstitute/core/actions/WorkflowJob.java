package eu.vnagy.hubstitute.core.actions;

import io.ebean.annotation.WhenCreated;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Lob;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * A job of a run, as the executor reports it, with its steps and its log.
 *
 * <p>The log is only ever appended to, with update queries ({@link WorkflowRunRepository}), so it
 * isn't loaded with the job. {@code logToken} makes the URL the log is downloaded from, as GitHub's
 * signed log URLs do.
 */
@Entity
@Table(
    name = "workflow_job",
    uniqueConstraints = @UniqueConstraint(columnNames = {"run_id", "run_attempt", "job_key"}))
public class WorkflowJob {

  /** Numeric, because GitHub's API exposes job IDs as integers (DESIGN.md §6). */
  @Id private Long id;

  @Version private Instant version;

  @ManyToOne(optional = false)
  @JoinColumn(name = "run_id")
  private WorkflowRun run;

  /** The attempt of the run the job is part of. */
  @Column(nullable = false)
  private int runAttempt;

  /** What the executor calls the job. */
  @Column(nullable = false, length = 255)
  private String jobKey;

  @Column(nullable = false, length = 255)
  private String name;

  @Column(nullable = false, length = 20)
  private String status = WorkflowRun.IN_PROGRESS;

  @Column(length = 20)
  private String conclusion;

  @Column(nullable = false)
  private Instant startedAt;

  private Instant completedAt;

  @Column(nullable = false, length = 64)
  private String logToken;

  @Lob private String log;

  @OneToMany(mappedBy = "job")
  @OrderBy("number")
  private List<WorkflowStep> steps = new ArrayList<>();

  @WhenCreated private Instant createdAt;

  protected WorkflowJob() {}

  public WorkflowJob(
      WorkflowRun run, String jobKey, String name, Instant startedAt, String logToken) {
    this.run = run;
    this.runAttempt = run.getRunAttempt();
    this.jobKey = jobKey;
    this.name = name;
    this.startedAt = startedAt;
    this.logToken = logToken;
  }

  public Long getId() {
    return id;
  }

  public WorkflowRun getRun() {
    return run;
  }

  public int getRunAttempt() {
    return runAttempt;
  }

  public String getJobKey() {
    return jobKey;
  }

  public String getName() {
    return name;
  }

  public String getStatus() {
    return status;
  }

  public String getConclusion() {
    return conclusion;
  }

  public boolean isCompleted() {
    return WorkflowRun.COMPLETED.equals(status);
  }

  public void complete(String conclusion, Instant at) {
    this.status = WorkflowRun.COMPLETED;
    this.conclusion = conclusion;
    this.completedAt = at;
  }

  public Instant getStartedAt() {
    return startedAt;
  }

  public Instant getCompletedAt() {
    return completedAt;
  }

  public String getLogToken() {
    return logToken;
  }

  /** The log; only loaded where asked for ({@link WorkflowRepository#log}). */
  String log() {
    return log == null ? "" : log;
  }

  public List<WorkflowStep> getSteps() {
    return steps;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}
