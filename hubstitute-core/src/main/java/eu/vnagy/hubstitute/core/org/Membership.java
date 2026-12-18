package eu.vnagy.hubstitute.core.org;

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
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

/**
 * A user's membership of an organisation. Memberships are active as soon as they exist: hubstitute
 * has no invitations (DESIGN.md §5).
 */
@Entity
@Table(
    name = "org_membership",
    uniqueConstraints = @UniqueConstraint(columnNames = {"organization_id", "user_id"}))
public class Membership {

  /** GitHub's API never shows a membership's ID, so it's a UUID (DESIGN.md §6). */
  @Id private UUID id;

  @Version private Instant version;

  @ManyToOne(optional = false)
  @JoinColumn(name = "organization_id")
  private Account organization;

  @ManyToOne(optional = false)
  @JoinColumn(name = "user_id")
  private Account user;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private MembershipRole role;

  @WhenCreated private Instant createdAt;

  @WhenModified private Instant updatedAt;

  protected Membership() {}

  public Membership(Account organization, Account user, MembershipRole role) {
    this.organization = organization;
    this.user = user;
    this.role = role;
  }

  public Account getOrganization() {
    return organization;
  }

  public Account getUser() {
    return user;
  }

  public void setRole(MembershipRole role) {
    this.role = role;
  }

  public boolean isOwner() {
    return role == MembershipRole.ADMIN;
  }
}
