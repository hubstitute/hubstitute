package eu.vnagy.hubstitute.core.actions.secrets;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.repo.Repo;
import io.ebean.annotation.WhenCreated;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

/**
 * The key pair clients encrypt a repository's or an organisation's Actions secrets for (DESIGN.md
 * §8). Made the first time it's asked for, and kept, so that clients may cache the public key.
 */
@Entity
@Table(
    name = "actions_key_pair",
    uniqueConstraints = {
      @UniqueConstraint(columnNames = "repository_id"),
      @UniqueConstraint(columnNames = "organization_id")
    })
public class ActionsKeyPair {

  @Id private UUID id;

  @Version private Instant version;

  /** The repository's, or {@code null} for an organisation's. */
  @ManyToOne
  @JoinColumn(name = "repository_id")
  private Repo repository;

  /** The organisation's, or {@code null} for a repository's. */
  @ManyToOne
  @JoinColumn(name = "organization_id")
  private Account organization;

  /** GitHub's {@code key_id}: a number, as a string. */
  @Column(nullable = false, length = 32)
  private String keyId;

  /** Base64. */
  @Column(nullable = false, length = 64)
  private String publicKey;

  /** Encrypted with the {@link SecretCipher}. */
  @Column(nullable = false, length = 255)
  private String privateKey;

  @WhenCreated private Instant createdAt;

  protected ActionsKeyPair() {}

  ActionsKeyPair(
      Repo repository, Account organization, String keyId, String publicKey, String privateKey) {
    this.repository = repository;
    this.organization = organization;
    this.keyId = keyId;
    this.publicKey = publicKey;
    this.privateKey = privateKey;
  }

  public String getKeyId() {
    return keyId;
  }

  public String getPublicKey() {
    return publicKey;
  }

  String getPrivateKey() {
    return privateKey;
  }
}
