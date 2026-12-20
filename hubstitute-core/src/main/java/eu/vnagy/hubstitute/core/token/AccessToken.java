package eu.vnagy.hubstitute.core.token;

import eu.vnagy.hubstitute.core.account.Account;
import io.ebean.annotation.WhenCreated;
import io.ebean.annotation.WhenModified;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * A hubstitute token (DESIGN.md §5): an opaque, long-lived, PAT-like secret. Only its SHA-256 hash
 * is stored, so the token itself is shown once, when it's created.
 */
@Entity
@Table(name = "access_token")
public class AccessToken {

  /** GitHub's API shows an authorization's numeric ID, so this is a sequence (DESIGN.md §6). */
  @Id private Long id;

  @Version private Instant version;

  @ManyToOne(optional = false)
  @JoinColumn(name = "account_id")
  private Account account;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private TokenKind kind;

  /** Hex SHA-256 of the token: GitHub's {@code hashed_token}. */
  @Column(nullable = false, length = 64, unique = true)
  private String tokenHash;

  @Column(nullable = false, length = 8)
  private String tokenLastEight;

  /** Space-separated, as in OAuth. Scopes are stored and echoed, not enforced (DESIGN.md §5). */
  @Column(nullable = false, length = 4000)
  private String scopes;

  @Column(length = 1024)
  private String note;

  @Column(length = 2048)
  private String noteUrl;

  @Column(length = 255)
  private String fingerprint;

  /** For a {@link TokenKind#WORKFLOW} token, the repository it works for. */
  private Long repositoryId;

  /** For an {@link TokenKind#INSTALLATION} token: its installation. */
  private Long installationId;

  /**
   * For an {@link TokenKind#INSTALLATION} token: the repositories it works for, comma-separated.
   */
  @Column(length = 4000)
  private String repositoryIds;

  /** For an {@link TokenKind#INSTALLATION} token: what it may do there. */
  @Column(length = 20)
  private String permission;

  /** When it stops working; {@code null} for tokens that don't expire. */
  private Instant expiresAt;

  @WhenCreated private Instant createdAt;

  @WhenModified private Instant updatedAt;

  protected AccessToken() {}

  public AccessToken(
      Account account,
      TokenKind kind,
      String tokenHash,
      String tokenLastEight,
      List<String> scopes) {
    this.account = account;
    this.kind = kind;
    this.tokenHash = tokenHash;
    this.tokenLastEight = tokenLastEight;
    this.scopes = String.join(" ", scopes);
  }

  public Long getId() {
    return id;
  }

  public Account getAccount() {
    return account;
  }

  public String getTokenHash() {
    return tokenHash;
  }

  public String getTokenLastEight() {
    return tokenLastEight;
  }

  public List<String> getScopes() {
    return scopes.isEmpty() ? List.of() : Arrays.asList(scopes.split(" "));
  }

  public String getNote() {
    return note;
  }

  public String getNoteUrl() {
    return noteUrl;
  }

  public String getFingerprint() {
    return fingerprint;
  }

  public void setDescription(String note, String noteUrl, String fingerprint) {
    this.note = note;
    this.noteUrl = noteUrl;
    this.fingerprint = fingerprint;
  }

  public Long getRepositoryId() {
    return repositoryId;
  }

  public void setRepositoryId(Long repositoryId) {
    this.repositoryId = repositoryId;
  }

  public TokenKind getKind() {
    return kind;
  }

  public Long getInstallationId() {
    return installationId;
  }

  public java.util.Set<Long> getRepositoryIds() {
    return repositoryIds == null || repositoryIds.isEmpty()
        ? java.util.Set.of()
        : Arrays.stream(repositoryIds.split(","))
            .map(Long::valueOf)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
  }

  public String getPermission() {
    return permission;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  void setInstallation(
      long installationId,
      java.util.Collection<Long> repositoryIds,
      String permission,
      Instant expiresAt) {
    this.installationId = installationId;
    this.repositoryIds =
        repositoryIds.stream()
            .map(String::valueOf)
            .collect(java.util.stream.Collectors.joining(","));
    this.permission = permission;
    this.expiresAt = expiresAt;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
