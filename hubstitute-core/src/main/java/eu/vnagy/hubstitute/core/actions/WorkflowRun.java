package eu.vnagy.hubstitute.core.actions;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.pull.PullRequest;
import eu.vnagy.hubstitute.core.repo.Repo;
import io.ebean.annotation.WhenCreated;
import io.ebean.annotation.WhenModified;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Lob;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import tools.jackson.databind.JsonNode;

/**
 * A run of a workflow: {@code queued}, then {@code in_progress}, then {@code completed} with a
 * conclusion (DESIGN.md §8). The executor drives it through a {@link
 * eu.vnagy.hubstitute.core.actions.executor.RunListener}; it never writes here itself.
 */
@Entity
@Table(name = "workflow_run")
public class WorkflowRun {

  public static final String QUEUED = "queued";
  public static final String IN_PROGRESS = "in_progress";
  public static final String COMPLETED = "completed";

  /** Numeric, because GitHub's API exposes run IDs as integers (DESIGN.md §6). */
  @Id private Long id;

  @Version private Instant version;

  @ManyToOne(optional = false)
  @JoinColumn(name = "repository_id")
  private Repo repository;

  @ManyToOne(optional = false)
  @JoinColumn(name = "workflow_id")
  private Workflow workflow;

  @Column(nullable = false)
  private int runNumber;

  /** Counts the run's re-runs up: the run is its latest attempt. */
  @Column(nullable = false)
  private int runAttempt = 1;

  /** The workflow's name when the run was created. */
  @Column(nullable = false, length = 255)
  private String name;

  /** What the run's list shows: its {@code run-name}, evaluated, or the event's default. */
  @Column(nullable = false, length = 1024)
  private String displayTitle;

  @Column(nullable = false, length = 50)
  private String event;

  @Column(nullable = false, length = 20)
  private String status = QUEUED;

  @Column(length = 20)
  private String conclusion;

  @Column(nullable = false, length = 255)
  private String headBranch;

  @Column(nullable = false, length = 40)
  private String headSha;

  @ManyToOne(optional = false)
  @JoinColumn(name = "actor_id")
  private Account actor;

  /** Who started the latest attempt, if not {@link #actor}: who re-ran it. */
  @ManyToOne
  @JoinColumn(name = "triggering_actor_id")
  private Account triggeringActor;

  /** {@code GITHUB_REF}; runs from before it was kept have none. */
  @Column(length = 255)
  private String ref;

  /** {@code GITHUB_SHA}; runs from before it was kept have none. */
  @Column(length = 40)
  private String sha;

  /** For a {@code pull_request} run, its pull request. */
  @ManyToOne
  @JoinColumn(name = "pull_request_id")
  private PullRequest pullRequest;

  /**
   * The issue or pull request whose event triggered the run ({@code issues}, {@code issue_comment},
   * {@code pull_request}, …); {@code null} for other runs.
   */
  private Integer issueNumber;

  /** The dispatch's inputs, as a JSON object. */
  @Column(nullable = false, length = 65536)
  private String inputs;

  /** The event, as GitHub's webhook payload has it (JSON); what the executor gets. */
  @Lob private String eventPayload;

  @Column(nullable = false)
  private boolean cancelRequested;

  /** The run's {@code GITHUB_TOKEN} while it has one (DESIGN.md §5). */
  private Long tokenId;

  private Instant runStartedAt;

  @WhenCreated private Instant createdAt;

  @WhenModified private Instant updatedAt;

  protected WorkflowRun() {}

  public WorkflowRun(
      Workflow workflow,
      int runNumber,
      String name,
      String displayTitle,
      String event,
      String headBranch,
      String headSha,
      Account actor,
      String inputs,
      String eventPayload) {
    this.repository = workflow.getRepository();
    this.workflow = workflow;
    this.runNumber = runNumber;
    this.name = name;
    this.displayTitle =
        displayTitle.length() > 1024 ? displayTitle.substring(0, 1024) : displayTitle;
    this.event = event;
    this.headBranch = headBranch;
    this.headSha = headSha;
    this.actor = actor;
    this.inputs = inputs;
    this.eventPayload = eventPayload;
  }

  /**
   * The number of the issue or pull request an event payload is about: its {@code issue}'s, or its
   * {@code pull_request}'s; {@code null} if it's about neither.
   */
  static Integer issueNumber(JsonNode payload) {
    for (String about : new String[] {"issue", "pull_request"}) {
      JsonNode number = payload.path(about).path("number");
      if (number.isIntegralNumber()) {
        return number.intValue();
      }
    }
    return null;
  }

  void setRefAndSha(String ref, String sha) {
    this.ref = ref;
    this.sha = sha;
  }

  /**
   * {@code GITHUB_REF}: the full ref the run is for. Runs from before it was kept had a branch's
   * ({@code head_branch}).
   */
  public String getRef() {
    return ref != null ? ref : org.eclipse.jgit.lib.Constants.R_HEADS + headBranch;
  }

  /** {@code GITHUB_SHA}: the commit the run runs; {@code head_sha} for runs from before. */
  public String getSha() {
    return sha != null ? sha : headSha;
  }

  public int getRunAttempt() {
    return runAttempt;
  }

  /** Who started the latest attempt: its actor, or who re-ran it. */
  public Account getTriggeringActor() {
    return triggeringActor != null ? triggeringActor : actor;
  }

  /**
   * The run's next attempt, started by {@code by}: {@code queued} again, as if new. The caller
   * keeps the attempt that ended ({@link WorkflowRunAttempt}).
   */
  void rerun(Account by) {
    this.runAttempt++;
    this.triggeringActor = by;
    this.status = QUEUED;
    this.conclusion = null;
    this.cancelRequested = false;
    this.runStartedAt = null;
  }

  public Integer getIssueNumber() {
    return issueNumber;
  }

  void setIssueNumber(Integer issueNumber) {
    this.issueNumber = issueNumber;
  }

  public PullRequest getPullRequest() {
    return pullRequest;
  }

  void setPullRequest(PullRequest pullRequest) {
    this.pullRequest = pullRequest;
  }

  public String getDisplayTitle() {
    return displayTitle;
  }

  public Long getId() {
    return id;
  }

  public Repo getRepository() {
    return repository;
  }

  public Workflow getWorkflow() {
    return workflow;
  }

  public int getRunNumber() {
    return runNumber;
  }

  public String getName() {
    return name;
  }

  public String getEvent() {
    return event;
  }

  public String getStatus() {
    return status;
  }

  public String getConclusion() {
    return conclusion;
  }

  public boolean isCompleted() {
    return COMPLETED.equals(status);
  }

  public void start(Instant at) {
    this.status = IN_PROGRESS;
    this.runStartedAt = at;
  }

  public void complete(String conclusion) {
    this.status = COMPLETED;
    this.conclusion = conclusion;
  }

  public String getHeadBranch() {
    return headBranch;
  }

  public String getHeadSha() {
    return headSha;
  }

  public Account getActor() {
    return actor;
  }

  public String getInputs() {
    return inputs;
  }

  public String getEventPayload() {
    return eventPayload;
  }

  public boolean isCancelRequested() {
    return cancelRequested;
  }

  public void requestCancel() {
    this.cancelRequested = true;
  }

  public Long getTokenId() {
    return tokenId;
  }

  public void setTokenId(Long tokenId) {
    this.tokenId = tokenId;
  }

  public Instant getRunStartedAt() {
    return runStartedAt;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
