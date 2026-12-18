package eu.vnagy.hubstitute.core.account;

import io.ebean.annotation.WhenCreated;
import io.ebean.annotation.WhenModified;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * A GitHub account: a user (phase 1) or an organisation (phase 2).
 *
 * <p>Logins are unique case-insensitively, as on GitHub. {@code loginKey} holds the lower-cased
 * login, so that uniqueness and lookups don't depend on database-specific collations.
 *
 * <p>Users created from an OIDC token are keyed by issuer and subject (DESIGN.md §5). Users that a
 * site admin created ({@code POST /admin/users}) have no OIDC identity until they first log in.
 * Organisations never have one.
 */
@Entity
@Table(
    name = "account",
    uniqueConstraints = @UniqueConstraint(columnNames = {"oidc_issuer", "oidc_subject"}))
public class Account {

  /** GitHub's limit for logins. */
  public static final int MAX_LOGIN_LENGTH = 39;

  /**
   * GitHub's rules for logins: letters, digits and single hyphens, not at the start or end, at most
   * 39 characters. Since a login can't start with an underscore, {@code /_hubstitute} never clashes
   * with a login.
   */
  private static final Pattern LOGIN =
      Pattern.compile(
          "[A-Za-z0-9](?:[A-Za-z0-9]|-(?=[A-Za-z0-9])){0,%d}".formatted(MAX_LOGIN_LENGTH - 1));

  /**
   * Numeric, because GitHub's API exposes account IDs as integers. Tables whose IDs the API doesn't
   * expose as numbers use UUIDs (DESIGN.md §6).
   */
  @Id private Long id;

  /** Optimistic locking: Ebean sets it to the time of every update. */
  @Version private Instant version;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private AccountType type;

  @Column(nullable = false, length = MAX_LOGIN_LENGTH)
  private String login;

  @Column(nullable = false, length = MAX_LOGIN_LENGTH, unique = true)
  private String loginKey;

  @Column(length = 255)
  private String name;

  @Column(length = 255)
  private String email;

  @Column(nullable = false)
  private boolean siteAdmin;

  @Column(length = 1024)
  private String oidcIssuer;

  @Column(length = 255)
  private String oidcSubject;

  @WhenCreated private Instant createdAt;

  @WhenModified private Instant updatedAt;

  protected Account() {}

  public Account(AccountType type, String login) {
    this.type = type;
    setLogin(login);
  }

  public static String loginKey(String login) {
    return login.toLowerCase(Locale.ROOT);
  }

  public static boolean isValidLogin(String login) {
    return login != null && LOGIN.matcher(login).matches();
  }

  public Long getId() {
    return id;
  }

  public AccountType getType() {
    return type;
  }

  public String getLogin() {
    return login;
  }

  public void setLogin(String login) {
    this.login = login;
    this.loginKey = loginKey(login);
  }

  public String getName() {
    return name;
  }

  public void setName(String name) {
    this.name = name;
  }

  public String getEmail() {
    return email;
  }

  public void setEmail(String email) {
    this.email = email;
  }

  public boolean isSiteAdmin() {
    return siteAdmin;
  }

  public void setSiteAdmin(boolean siteAdmin) {
    this.siteAdmin = siteAdmin;
  }

  public void setOidcIdentity(String issuer, String subject) {
    this.oidcIssuer = issuer;
    this.oidcSubject = subject;
  }

  /** A user no OIDC identity has logged in as yet: one a site admin created. */
  public boolean isUnclaimedUser() {
    return type == AccountType.USER && oidcIssuer == null;
  }

  public boolean isOrganization() {
    return type == AccountType.ORGANIZATION;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
