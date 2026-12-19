package eu.vnagy.hubstitute.core.actions;

import eu.vnagy.hubstitute.core.repo.Repo;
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
 * A workflow file a repository has, or had, on its default branch. The row gives it a stable ID and
 * counts its runs; what the workflow says is read from git (DESIGN.md §8).
 */
@Entity
@Table(
    name = "workflow",
    uniqueConstraints = @UniqueConstraint(columnNames = {"repository_id", "path"}))
public class Workflow {

  /** Numeric, because GitHub's API exposes workflow IDs as integers (DESIGN.md §6). */
  @Id private Long id;

  @Version private Instant version;

  @ManyToOne(optional = false)
  @JoinColumn(name = "repository_id")
  private Repo repository;

  /** E.g. {@code .github/workflows/ci.yml}. */
  @Column(nullable = false, length = 255)
  private String path;

  /** The number the last run got; runs are numbered per workflow, as on GitHub. */
  @Column(nullable = false)
  private int lastRunNumber;

  @WhenCreated private Instant createdAt;

  @WhenModified private Instant updatedAt;

  protected Workflow() {}

  public Workflow(Repo repository, String path) {
    this.repository = repository;
    this.path = path;
  }

  public Long getId() {
    return id;
  }

  public Repo getRepository() {
    return repository;
  }

  public String getPath() {
    return path;
  }

  /** The file name, by which the API finds a workflow too: {@code ci.yml}. */
  public String getFileName() {
    return path.substring(path.lastIndexOf('/') + 1);
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
