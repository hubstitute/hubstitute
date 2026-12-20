package eu.vnagy.hubstitute.core.actions.secrets;

import eu.vnagy.hubstitute.core.account.Account;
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
import jakarta.persistence.Lob;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * An Actions secret or variable (DESIGN.md §8), of a repository or an organisation. A secret's
 * value is encrypted with the {@link SecretCipher}; a variable's is plain text.
 */
@Entity
@Table(
    name = "actions_value",
    uniqueConstraints = {
      @UniqueConstraint(columnNames = {"kind", "repository_id", "name"}),
      @UniqueConstraint(columnNames = {"kind", "organization_id", "name"})
    })
public class ActionsValue {

  /** Secret or variable. */
  public enum Kind {
    SECRET,
    VARIABLE
  }

  /** Which of an organisation's repositories get it, as GitHub names it. */
  public enum Visibility {
    ALL,
    PRIVATE,
    SELECTED
  }

  @Id private UUID id;

  @Version private Instant version;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 10)
  private Kind kind;

  @ManyToOne
  @JoinColumn(name = "repository_id")
  private Repo repository;

  @ManyToOne
  @JoinColumn(name = "organization_id")
  private Account organization;

  /** Upper case: names are case-insensitive. */
  @Column(nullable = false, length = 255)
  private String name;

  @Lob
  @Column(nullable = false)
  private String value;

  /** An organisation's only. */
  @Enumerated(EnumType.STRING)
  @Column(length = 10)
  private Visibility visibility;

  /** For {@link Visibility#SELECTED}. */
  @ManyToMany
  @JoinTable(
      name = "actions_value_repository",
      joinColumns = @JoinColumn(name = "actions_value_id"),
      inverseJoinColumns = @JoinColumn(name = "repository_id"))
  private List<Repo> repositories = new ArrayList<>();

  @WhenCreated private Instant createdAt;

  @WhenModified private Instant updatedAt;

  protected ActionsValue() {}

  ActionsValue(Kind kind, Repo repository, Account organization, String name) {
    this.kind = kind;
    this.repository = repository;
    this.organization = organization;
    this.name = name;
  }

  public Kind getKind() {
    return kind;
  }

  public String getName() {
    return name;
  }

  void setName(String name) {
    this.name = name;
  }

  String getValue() {
    return value;
  }

  void setValue(String value) {
    this.value = value;
  }

  public Visibility getVisibility() {
    return visibility;
  }

  void setVisibility(Visibility visibility) {
    this.visibility = visibility;
  }

  public List<Repo> getRepositories() {
    return repositories;
  }

  void setRepositories(List<Repo> repositories) {
    this.repositories = repositories;
  }

  public Account getOrganization() {
    return organization;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
