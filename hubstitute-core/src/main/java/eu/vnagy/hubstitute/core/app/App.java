package eu.vnagy.hubstitute.core.app;

import eu.vnagy.hubstitute.core.account.Account;
import io.ebean.annotation.WhenCreated;
import io.ebean.annotation.WhenModified;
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
 * A GitHub App (DESIGN.md §5, "GitHub Apps"): registered over the admin API, with a key pair whose
 * public half hubstitute keeps, and a bot account its installation tokens act as. Table {@code
 * github_app}.
 */
@Entity
@Table(name = "github_app")
public class App {

  /** Numeric, because GitHub's API exposes app IDs as integers (DESIGN.md §6). */
  @Id private Long id;

  @Version private Instant version;

  @Column(nullable = false, length = 34, unique = true)
  private String slug;

  @Column(nullable = false, length = 255, unique = true)
  private String name;

  @Column(nullable = false, length = 20, unique = true)
  private String clientId;

  @Column(length = 1024)
  private String description;

  @ManyToOne(optional = false)
  @JoinColumn(name = "owner_id")
  private Account owner;

  @OneToOne(optional = false)
  @JoinColumn(name = "bot_id")
  private Account bot;

  /** The public key, X.509 ({@code SubjectPublicKeyInfo}) DER, in Base64. */
  @Column(nullable = false, length = 2048)
  private String publicKey;

  /** What it may do, as JSON: {@code {"issues": "write", …}}. */
  @Column(nullable = false, length = 4000)
  private String permissions;

  @WhenCreated private Instant createdAt;

  @WhenModified private Instant updatedAt;

  protected App() {}

  App(
      String slug,
      String name,
      String clientId,
      String description,
      Account owner,
      Account bot,
      String publicKey,
      String permissions) {
    this.slug = slug;
    this.name = name;
    this.clientId = clientId;
    this.description = description;
    this.owner = owner;
    this.bot = bot;
    this.publicKey = publicKey;
    this.permissions = permissions;
  }

  public Long getId() {
    return id;
  }

  public String getSlug() {
    return slug;
  }

  public String getName() {
    return name;
  }

  public String getClientId() {
    return clientId;
  }

  public String getDescription() {
    return description;
  }

  public Account getOwner() {
    return owner;
  }

  public Account getBot() {
    return bot;
  }

  String getPublicKey() {
    return publicKey;
  }

  String getPermissions() {
    return permissions;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
