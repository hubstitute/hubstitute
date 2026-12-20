package eu.vnagy.hubstitute.core.issue;

import eu.vnagy.hubstitute.core.repo.Repo;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Comparator;
import java.util.Locale;

/**
 * A repository's label (DESIGN.md §5, "Labels"). Names are unique in the repository ignoring case,
 * as on GitHub: {@code nameKey} is the name in lower case. Table {@code repository_label}.
 */
@Entity
@Table(
    name = "repository_label",
    uniqueConstraints = @UniqueConstraint(columnNames = {"repository_id", "name_key"}))
public class Label {

  /** Labels sort by name, ignoring case. */
  public static final Comparator<Label> BY_NAME =
      Comparator.comparing(Label::getNameKey).thenComparing(Label::getName);

  /** GitHub's colour for labels made without one, and for those made by adding them to issues. */
  public static final String DEFAULT_COLOR = "ededed";

  /** Numeric, because GitHub's API exposes label IDs as integers (DESIGN.md §6). */
  @Id private Long id;

  @Version private Instant version;

  @ManyToOne(optional = false)
  @JoinColumn(name = "repository_id")
  private Repo repository;

  @Column(nullable = false, length = 255)
  private String name;

  @Column(nullable = false, length = 255)
  private String nameKey;

  @Column(nullable = false, length = 6)
  private String color;

  @Column(length = 100)
  private String description;

  protected Label() {}

  Label(Repo repository, String name, String color, String description) {
    this.repository = repository;
    setName(name);
    this.color = color;
    this.description = description;
  }

  /** How a name is compared. */
  static String key(String name) {
    return name.toLowerCase(Locale.ROOT);
  }

  public Long getId() {
    return id;
  }

  public Repo getRepository() {
    return repository;
  }

  public String getName() {
    return name;
  }

  String getNameKey() {
    return nameKey;
  }

  void setName(String name) {
    this.name = name;
    this.nameKey = key(name);
  }

  public String getColor() {
    return color;
  }

  void setColor(String color) {
    this.color = color;
  }

  public String getDescription() {
    return description;
  }

  void setDescription(String description) {
    this.description = description;
  }
}
