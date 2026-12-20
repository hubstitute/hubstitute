package eu.vnagy.hubstitute.core.issue;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.pull.PullRequest;
import eu.vnagy.hubstitute.core.repo.Repo;
import io.ebean.annotation.WhenCreated;
import io.ebean.annotation.WhenModified;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * An issue of a repository. Its number is unique in the repository and comes from the repository's
 * sequence. A pull request is an issue too (as on GitHub): its {@link PullRequest} holds the rest.
 *
 * <p>The comment count is kept here, so that issues can be sorted by it. Comments change it with
 * update queries ({@link IssueRepository#commentAdded}), so that a new comment never makes a
 * concurrent change to the issue fail its optimistic lock.
 */
@Entity
@Table(
    name = "issue",
    uniqueConstraints = @UniqueConstraint(columnNames = {"repository_id", "number"}))
public class Issue {

  /** GitHub's limit for titles. */
  public static final int MAX_TITLE_LENGTH = 256;

  /** GitHub's limit for issue and comment bodies. */
  public static final int MAX_BODY_LENGTH = 65536;

  /** Numeric, because GitHub's API exposes issue IDs as integers (DESIGN.md §6). */
  @Id private Long id;

  @Version private Instant version;

  @ManyToOne(optional = false)
  @JoinColumn(name = "repository_id")
  private Repo repository;

  @Column(nullable = false)
  private int number;

  @Column(nullable = false, length = MAX_TITLE_LENGTH)
  private String title;

  @Column(length = MAX_BODY_LENGTH)
  private String body;

  /** Who opened the issue: GitHub's {@code user}. */
  @ManyToOne(optional = false)
  @JoinColumn(name = "user_id")
  private Account user;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 10)
  private IssueState state = IssueState.OPEN;

  /** GitHub's {@code state_reason}: {@code completed}, {@code not_planned}, … */
  @Column(length = 20)
  private String stateReason;

  private Instant closedAt;

  @ManyToOne
  @JoinColumn(name = "closed_by_id")
  private Account closedBy;

  @ManyToMany
  @JoinTable(
      name = "issue_assignee",
      joinColumns = @JoinColumn(name = "issue_id"),
      inverseJoinColumns = @JoinColumn(name = "account_id"))
  private List<Account> assignees = new ArrayList<>();

  @ManyToMany
  @JoinTable(
      name = "issue_label",
      joinColumns = @JoinColumn(name = "issue_id"),
      inverseJoinColumns = @JoinColumn(name = "label_id"))
  private List<Label> labels = new ArrayList<>();

  @Column(nullable = false)
  private int commentCount;

  /** What this issue has as a pull request, if it is one. */
  @OneToOne(mappedBy = "issue")
  private PullRequest pullRequest;

  @WhenCreated private Instant createdAt;

  @WhenModified private Instant updatedAt;

  protected Issue() {}

  public Issue(Repo repository, int number, Account user) {
    this.repository = repository;
    this.number = number;
    this.user = user;
  }

  public Long getId() {
    return id;
  }

  public Repo getRepository() {
    return repository;
  }

  public int getNumber() {
    return number;
  }

  public String getTitle() {
    return title;
  }

  public void setTitle(String title) {
    this.title = title;
  }

  public String getBody() {
    return body;
  }

  public void setBody(String body) {
    this.body = body;
  }

  public Account getUser() {
    return user;
  }

  public IssueState getState() {
    return state;
  }

  public String getStateReason() {
    return stateReason;
  }

  public Instant getClosedAt() {
    return closedAt;
  }

  public Account getClosedBy() {
    return closedBy;
  }

  /** Closes the issue, or reopens it, recording who did it and why. */
  public void setState(IssueState state, String reason, Account by, Instant at) {
    this.state = state;
    this.stateReason = reason;
    this.closedAt = state == IssueState.CLOSED ? at : null;
    this.closedBy = state == IssueState.CLOSED ? by : null;
  }

  public List<Account> getAssignees() {
    return assignees;
  }

  public void setAssignees(List<Account> assignees) {
    this.assignees.clear();
    this.assignees.addAll(assignees);
  }

  /** Its labels, sorted by name. */
  public List<Label> getLabels() {
    return labels.stream().sorted(Label.BY_NAME).toList();
  }

  void setLabels(List<Label> labels) {
    this.labels.clear();
    this.labels.addAll(labels);
  }

  /** The pull request this issue is, or {@code null} for a plain issue. */
  public PullRequest getPullRequest() {
    return pullRequest;
  }

  public int getCommentCount() {
    return commentCount;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
