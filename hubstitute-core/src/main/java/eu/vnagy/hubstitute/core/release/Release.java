package eu.vnagy.hubstitute.core.release;

import eu.vnagy.hubstitute.core.account.Account;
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
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;

/**
 * A release (DESIGN.md §5, "Releases (v1)"): a tag, with notes and assets. Its tag lives in git;
 * the release names it. Table {@code repository_release}, as {@code release} is a reserved word in
 * some databases.
 */
@Entity
@Table(
    name = "repository_release",
    uniqueConstraints = @UniqueConstraint(columnNames = {"repository_id", "tag_name"}))
public class Release {

  /** Numeric, because GitHub's API exposes release IDs as integers (DESIGN.md §6). */
  @Id private Long id;

  @Version private Instant version;

  @ManyToOne(optional = false)
  @JoinColumn(name = "repository_id")
  private Repo repository;

  @Column(nullable = false, length = 255)
  private String tagName;

  @Column(nullable = false, length = 255)
  private String targetCommitish;

  @Column(length = 255)
  private String name;

  @Lob private String body;

  @Column(nullable = false)
  private boolean draft;

  @Column(nullable = false)
  private boolean prerelease;

  @ManyToOne(optional = false)
  @JoinColumn(name = "author_id")
  private Account author;

  private Instant publishedAt;

  @WhenCreated private Instant createdAt;

  @WhenModified private Instant updatedAt;

  protected Release() {}

  Release(Repo repository, Account author) {
    this.repository = repository;
    this.author = author;
  }

  public Long getId() {
    return id;
  }

  public Repo getRepository() {
    return repository;
  }

  public String getTagName() {
    return tagName;
  }

  void setTagName(String tagName) {
    this.tagName = tagName;
  }

  public String getTargetCommitish() {
    return targetCommitish;
  }

  void setTargetCommitish(String targetCommitish) {
    this.targetCommitish = targetCommitish;
  }

  public String getName() {
    return name;
  }

  void setName(String name) {
    this.name = name;
  }

  public String getBody() {
    return body;
  }

  void setBody(String body) {
    this.body = body;
  }

  public boolean isDraft() {
    return draft;
  }

  /** Publishing records when; a draft has no {@code published_at}. */
  void setDraft(boolean draft, Instant now) {
    this.draft = draft;
    this.publishedAt = draft ? null : (publishedAt == null ? now : publishedAt);
  }

  public boolean isPrerelease() {
    return prerelease;
  }

  void setPrerelease(boolean prerelease) {
    this.prerelease = prerelease;
  }

  public Account getAuthor() {
    return author;
  }

  public Instant getPublishedAt() {
    return publishedAt;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
