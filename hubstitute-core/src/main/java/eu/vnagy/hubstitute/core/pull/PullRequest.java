package eu.vnagy.hubstitute.core.pull;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.issue.Issue;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

/**
 * What a pull request has besides its issue: the issue holds its number, title, body, author,
 * state, assignees and comments, as on GitHub, where every pull request is an issue.
 *
 * <p>Where the branches point lives only in git (DESIGN.md §6). {@code headSha} and {@code baseSha}
 * are where they pointed when the pull request last changed state (opened, closed, reopened,
 * merged): historical facts, which answer for a closed pull request.
 */
@Entity
@Table(name = "pull_request")
public class PullRequest {

  /** Branch names are kept up to this length. */
  public static final int MAX_REF_LENGTH = 255;

  /** Numeric, because GitHub's API exposes pull request IDs as integers (DESIGN.md §6). */
  @Id private Long id;

  @Version private Instant version;

  @OneToOne(optional = false)
  @JoinColumn(name = "issue_id")
  private Issue issue;

  @Column(nullable = false, length = MAX_REF_LENGTH)
  private String headRef;

  @Column(nullable = false, length = MAX_REF_LENGTH)
  private String baseRef;

  @Column(nullable = false, length = 40)
  private String headSha;

  @Column(nullable = false, length = 40)
  private String baseSha;

  @Column(nullable = false)
  private boolean draft;

  @Column(nullable = false)
  private boolean maintainerCanModify;

  private Instant mergedAt;

  @ManyToOne
  @JoinColumn(name = "merged_by_id")
  private Account mergedBy;

  @Column(length = 40)
  private String mergeCommitSha;

  protected PullRequest() {}

  public PullRequest(Issue issue, String headRef, String baseRef) {
    this.issue = issue;
    this.headRef = headRef;
    this.baseRef = baseRef;
  }

  public Long getId() {
    return id;
  }

  public Issue getIssue() {
    return issue;
  }

  public String getHeadRef() {
    return headRef;
  }

  public String getBaseRef() {
    return baseRef;
  }

  public void setBaseRef(String baseRef) {
    this.baseRef = baseRef;
  }

  public String getHeadSha() {
    return headSha;
  }

  public String getBaseSha() {
    return baseSha;
  }

  /** Records where the branches point now. */
  public void setShas(String headSha, String baseSha) {
    this.headSha = headSha;
    this.baseSha = baseSha;
  }

  public boolean isDraft() {
    return draft;
  }

  public void setDraft(boolean draft) {
    this.draft = draft;
  }

  public boolean isMaintainerCanModify() {
    return maintainerCanModify;
  }

  public void setMaintainerCanModify(boolean maintainerCanModify) {
    this.maintainerCanModify = maintainerCanModify;
  }

  public boolean isMerged() {
    return mergedAt != null;
  }

  public String getMergeCommitSha() {
    return mergeCommitSha;
  }

  public Instant getMergedAt() {
    return mergedAt;
  }

  public Account getMergedBy() {
    return mergedBy;
  }

  public void setMerged(Account by, Instant at, String commitSha) {
    this.mergedBy = by;
    this.mergedAt = at;
    this.mergeCommitSha = commitSha;
  }
}
