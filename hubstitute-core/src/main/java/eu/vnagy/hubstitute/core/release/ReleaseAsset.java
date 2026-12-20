package eu.vnagy.hubstitute.core.release;

import eu.vnagy.hubstitute.core.account.Account;
import io.ebean.annotation.WhenCreated;
import io.ebean.annotation.WhenModified;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;

/**
 * A file of a release. Its bytes are a file in the repository's directory (DESIGN.md §6); this is
 * what's known about it.
 */
@Entity
@Table(
    name = "release_asset",
    uniqueConstraints = @UniqueConstraint(columnNames = {"release_id", "name"}))
public class ReleaseAsset {

  /** Numeric, because GitHub's API exposes asset IDs as integers (DESIGN.md §6). */
  @Id private Long id;

  @Version private Instant version;

  @ManyToOne(optional = false)
  @JoinColumn(name = "release_id")
  private Release release;

  @Column(nullable = false, length = 255)
  private String name;

  @Column(length = 255)
  private String label;

  @Column(nullable = false, length = 255)
  private String contentType;

  @Column(nullable = false)
  private long size;

  /** {@code sha256:} and the hex SHA-256 of the file. */
  @Column(nullable = false, length = 71)
  private String digest;

  @Column(nullable = false)
  private int downloadCount;

  @ManyToOne(optional = false)
  @JoinColumn(name = "uploader_id")
  private Account uploader;

  /** The credential in the download URL, as GitHub's signed URLs have one. */
  @Column(nullable = false, length = 64)
  private String downloadToken;

  @WhenCreated private Instant createdAt;

  @WhenModified private Instant updatedAt;

  protected ReleaseAsset() {}

  ReleaseAsset(
      Release release,
      String name,
      String label,
      String contentType,
      long size,
      String digest,
      Account uploader,
      String downloadToken) {
    this.release = release;
    this.name = name;
    this.label = label;
    this.contentType = contentType;
    this.size = size;
    this.digest = digest;
    this.uploader = uploader;
    this.downloadToken = downloadToken;
  }

  public Long getId() {
    return id;
  }

  public Release getRelease() {
    return release;
  }

  public String getName() {
    return name;
  }

  void setName(String name) {
    this.name = name;
  }

  public String getLabel() {
    return label;
  }

  void setLabel(String label) {
    this.label = label;
  }

  public String getContentType() {
    return contentType;
  }

  public long getSize() {
    return size;
  }

  public String getDigest() {
    return digest;
  }

  public int getDownloadCount() {
    return downloadCount;
  }

  public Account getUploader() {
    return uploader;
  }

  public String getDownloadToken() {
    return downloadToken;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
