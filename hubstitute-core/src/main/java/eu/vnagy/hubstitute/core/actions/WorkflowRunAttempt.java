package eu.vnagy.hubstitute.core.actions;

import eu.vnagy.hubstitute.core.account.Account;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;

/**
 * An earlier attempt of a run, as it ended (DESIGN.md §8): what of the run changed when it was
 * re-run. Its jobs are the run's jobs of that attempt.
 */
@Entity
@Table(
    name = "workflow_run_attempt",
    uniqueConstraints = @UniqueConstraint(columnNames = {"run_id", "run_attempt"}))
public class WorkflowRunAttempt {

  @Id private Long id;

  @ManyToOne(optional = false)
  @JoinColumn(name = "run_id")
  private WorkflowRun run;

  @Column(nullable = false)
  private int runAttempt;

  @Column(nullable = false, length = 20)
  private String conclusion;

  @ManyToOne(optional = false)
  @JoinColumn(name = "triggering_actor_id")
  private Account triggeringActor;

  private Instant runStartedAt;

  @Column(nullable = false)
  private Instant completedAt;

  protected WorkflowRunAttempt() {}

  /** The run's latest attempt, which has completed, before the run is re-run. */
  WorkflowRunAttempt(WorkflowRun run) {
    this.run = run;
    this.runAttempt = run.getRunAttempt();
    this.conclusion = run.getConclusion();
    this.triggeringActor = run.getTriggeringActor();
    this.runStartedAt = run.getRunStartedAt();
    this.completedAt = run.getUpdatedAt();
  }

  public WorkflowRun getRun() {
    return run;
  }

  public int getRunAttempt() {
    return runAttempt;
  }

  public String getConclusion() {
    return conclusion;
  }

  public Account getTriggeringActor() {
    return triggeringActor;
  }

  public Instant getRunStartedAt() {
    return runStartedAt;
  }

  public Instant getCompletedAt() {
    return completedAt;
  }
}
