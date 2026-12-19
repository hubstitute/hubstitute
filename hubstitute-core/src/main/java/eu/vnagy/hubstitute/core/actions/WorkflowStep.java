package eu.vnagy.hubstitute.core.actions;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;

/** A step of a job, numbered from 1, as the executor reports it. */
@Entity
@Table(
    name = "workflow_step",
    uniqueConstraints = @UniqueConstraint(columnNames = {"job_id", "number"}))
public class WorkflowStep {

  @Id private Long id;

  @Version private Instant version;

  @ManyToOne(optional = false)
  @JoinColumn(name = "job_id")
  private WorkflowJob job;

  @Column(nullable = false)
  private int number;

  @Column(nullable = false, length = 1024)
  private String name;

  @Column(nullable = false, length = 20)
  private String status = WorkflowRun.IN_PROGRESS;

  @Column(length = 20)
  private String conclusion;

  private Instant startedAt;

  private Instant completedAt;

  protected WorkflowStep() {}

  public WorkflowStep(WorkflowJob job, int number, String name, Instant startedAt) {
    this.job = job;
    this.number = number;
    this.name = name;
    this.startedAt = startedAt;
  }

  public WorkflowJob getJob() {
    return job;
  }

  public int getNumber() {
    return number;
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
}
