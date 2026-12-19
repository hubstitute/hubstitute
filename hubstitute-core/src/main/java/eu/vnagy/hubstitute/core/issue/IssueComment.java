package eu.vnagy.hubstitute.core.issue;

import eu.vnagy.hubstitute.core.account.Account;
import io.ebean.annotation.WhenCreated;
import io.ebean.annotation.WhenModified;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

/** A comment on an issue. */
@Entity
@Table(name = "issue_comment")
public class IssueComment {

  /** Numeric, because GitHub's API exposes comment IDs as integers (DESIGN.md §6). */
  @Id private Long id;

  @Version private Instant version;

  @ManyToOne(optional = false)
  @JoinColumn(name = "issue_id")
  private Issue issue;

  @ManyToOne(optional = false)
  @JoinColumn(name = "user_id")
  private Account user;

  @Column(nullable = false, length = Issue.MAX_BODY_LENGTH)
  private String body;

  @WhenCreated private Instant createdAt;

  @WhenModified private Instant updatedAt;

  protected IssueComment() {}

  public IssueComment(Issue issue, Account user, String body) {
    this.issue = issue;
    this.user = user;
    this.body = body;
  }

  public Long getId() {
    return id;
  }

  public Issue getIssue() {
    return issue;
  }

  public Account getUser() {
    return user;
  }

  public String getBody() {
    return body;
  }

  public void setBody(String body) {
    this.body = body;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
