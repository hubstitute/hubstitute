package eu.vnagy.hubstitute.core.app;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.repo.Repo;
import io.ebean.annotation.WhenCreated;
import io.ebean.annotation.WhenModified;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * An app's installation on a user or an organisation: for all of its repositories, or for selected
 * ones. It has the app's permissions. Table {@code app_installation}.
 */
@Entity
@Table(
    name = "app_installation",
    uniqueConstraints = @UniqueConstraint(columnNames = {"app_id", "account_id"}))
public class Installation {

  /** Numeric, because GitHub's API exposes installation IDs as integers (DESIGN.md §6). */
  @Id private Long id;

  @Version private Instant version;

  @ManyToOne(optional = false)
  @JoinColumn(name = "app_id")
  private App app;

  @ManyToOne(optional = false)
  @JoinColumn(name = "account_id")
  private Account account;

  /** Whether it's for all of the account's repositories, or for {@code repositories} only. */
  @Column(nullable = false)
  private boolean allRepositories;

  @ManyToMany
  @JoinTable(
      name = "app_installation_repository",
      joinColumns = @JoinColumn(name = "installation_id"),
      inverseJoinColumns = @JoinColumn(name = "repository_id"))
  private List<Repo> repositories = new ArrayList<>();

  @WhenCreated private Instant createdAt;

  @WhenModified private Instant updatedAt;

  protected Installation() {}

  Installation(App app, Account account, boolean allRepositories, List<Repo> repositories) {
    this.app = app;
    this.account = account;
    this.allRepositories = allRepositories;
    this.repositories.addAll(repositories);
  }

  public Long getId() {
    return id;
  }

  public App getApp() {
    return app;
  }

  public Account getAccount() {
    return account;
  }

  public boolean isAllRepositories() {
    return allRepositories;
  }

  public List<Repo> getRepositories() {
    return repositories;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
