package eu.vnagy.hubstitute.core.repo;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.account.AccountRepository;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.git.RefChange;
import eu.vnagy.hubstitute.core.git.RefsUpdated;
import eu.vnagy.hubstitute.core.org.MembershipRepository;
import io.ebean.DuplicateKeyException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Repositories: who may see and change them, and keeping each row and its bare git repository
 * consistent.
 *
 * <p>Access, as on GitHub: the owner of a user's repository has admin rights; for an
 * organisation's, owners have admin rights and members write access. Site admins have admin rights
 * everywhere. Everyone may read a public repository. Anyone without read access gets {@code 404},
 * as if the repository didn't exist.
 */
@Service
public class Repos {

  /** The default branch of new repositories, as on GitHub. */
  public static final String DEFAULT_BRANCH = "main";

  private static final Logger log = LoggerFactory.getLogger(Repos.class);
  private static final String RESOURCE = "Repository";
  private static final Pattern NOT_ALLOWED_IN_NAME = Pattern.compile("[^A-Za-z0-9._-]+");

  private final RepoRepository repos;
  private final AccountRepository accounts;
  private final MembershipRepository memberships;
  private final GitStorage git;
  private final ApplicationEventPublisher events;

  public Repos(
      RepoRepository repos,
      AccountRepository accounts,
      MembershipRepository memberships,
      GitStorage git,
      ApplicationEventPublisher events) {
    this.repos = repos;
    this.accounts = accounts;
    this.memberships = memberships;
    this.git = git;
    this.events = events;
  }

  /** A repository as one caller sees it. */
  public record Visible(Repo repo, RepoPermission permission) {}

  /**
   * What a create request asks for.
   *
   * @param settings applies the request's settings (description, merge strategies, …) to the new
   *     repository
   */
  public record NewRepo(
      String name,
      RepoVisibility visibility,
      boolean autoInit,
      String gitignoreTemplate,
      String licenseTemplate,
      String hashAlgorithm,
      Consumer<Repo> settings) {}

  /** {@code POST /user/repos}: a repository of the caller's own. */
  @Transactional
  public Visible createForUser(AuthenticatedAccount caller, NewRepo request) {
    requireCaller(caller);
    Account owner =
        accounts.findById(caller.id()).orElseThrow(ApiException::requiresAuthentication);
    return create(owner, caller, request);
  }

  /** {@code POST /orgs/{org}/repos}: for the organisation's members, as GitHub's default is. */
  @Transactional
  public Visible createInOrg(String orgLogin, AuthenticatedAccount caller, NewRepo request) {
    requireCaller(caller);
    Account org = accounts.findOrganization(orgLogin).orElseThrow(ApiException::notFound);
    if (!caller.siteAdmin() && memberships.find(org, caller.id()).isEmpty()) {
      throw ApiException.forbidden(
          "You need admin access to the organization before adding a repository to it.");
    }
    return create(org, caller, request);
  }

  private Visible create(Account owner, AuthenticatedAccount caller, NewRepo request) {
    if (request.name() == null) {
      throw ApiException.validationFailed(FieldError.missing(RESOURCE, "name"));
    }
    if (request.gitignoreTemplate() != null) {
      throw ApiException.validationFailed(
          FieldError.custom(
              RESOURCE, "gitignore_template", "hubstitute has no .gitignore templates"));
    }
    if (request.licenseTemplate() != null) {
      throw ApiException.validationFailed(
          FieldError.custom(RESOURCE, "license_template", "hubstitute has no license templates"));
    }
    if ("sha256".equals(request.hashAlgorithm())) {
      throw ApiException.validationFailed(
          FieldError.custom(RESOURCE, "hash_algorithm", "hubstitute only has SHA-1 repositories"));
    }
    Repo repo = new Repo(owner, normalizedName(request.name()), request.visibility());
    request.settings().accept(repo);
    validate(repo);
    save(repo);
    long id = repo.getId();
    // Consistency: the directory goes away again unless the row is committed.
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCompletion(int status) {
            if (status != STATUS_COMMITTED) {
              deleteDirectory(id);
            }
          }
        });
    git.create(id, DEFAULT_BRANCH);
    if (request.autoInit()) {
      git.commitInitialFile(id, readme(repo, accounts.findById(caller.id()).orElseThrow()));
    }
    return new Visible(repo, RepoPermission.ADMIN);
  }

  /** GitHub's first commit for {@code auto_init}: a README with the name and description. */
  private static GitStorage.InitialCommit readme(Repo repo, Account creator) {
    String content =
        "# "
            + repo.getName()
            + "\n"
            + (repo.getDescription() == null ? "" : repo.getDescription() + "\n");
    return new GitStorage.InitialCommit(
        "README.md", content, "Initial commit", GitIdentities.of(creator, Instant.now()));
  }

  /** A repository the caller may read; {@code 404} otherwise. */
  @Transactional(readOnly = true)
  public Visible get(String ownerLogin, String name, AuthenticatedAccount caller) {
    return find(ownerLogin, name, caller).orElseThrow(ApiException::notFound);
  }

  /** The same, as an {@link Optional}: empty where {@link #get} answers {@code 404}. */
  @Transactional(readOnly = true)
  public Optional<Visible> find(String ownerLogin, String name, AuthenticatedAccount caller) {
    return repos
        .find(ownerLogin, name)
        .map(repo -> new Visible(repo, permission(repo, caller)))
        .filter(visible -> visible.permission() != RepoPermission.NONE);
  }

  /**
   * A repository the caller may push to. Without credentials {@code 401}; with read access only
   * {@code 403}; archived repositories are read-only.
   */
  @Transactional(readOnly = true)
  public Visible requireWrite(String ownerLogin, String name, AuthenticatedAccount caller) {
    Visible visible = get(ownerLogin, name, caller);
    if (!visible.permission().atLeast(RepoPermission.WRITE)) {
      if (caller == null) {
        throw ApiException.requiresAuthentication();
      }
      throw ApiException.forbidden("Must have push access to Repository.");
    }
    if (visible.repo().isArchived()) {
      throw ApiException.forbidden("Repository was archived so is read-only.");
    }
    return visible;
  }

  /** {@code PATCH /repos/{owner}/{repo}}: for admins. */
  @Transactional
  public Visible update(
      String ownerLogin, String name, AuthenticatedAccount caller, RepoChanges changes) {
    Visible visible = requireAdmin(ownerLogin, name, caller);
    Repo repo = visible.repo();
    if (repo.isArchived() && !Boolean.FALSE.equals(changes.archived())) {
      throw ApiException.forbidden("Repository was archived so is read-only.");
    }
    if (changes.name() != null) {
      repo.setName(normalizedName(changes.name()));
    }
    changes.applySettings(repo);
    if (changes.archived() != null) {
      repo.setArchived(changes.archived());
    }
    validate(repo);
    if (changes.defaultBranch() != null) {
      setDefaultBranch(repo, changes.defaultBranch());
    }
    save(repo);
    return visible;
  }

  /** {@code DELETE /repos/{owner}/{repo}}: the row first, then the directory. */
  @Transactional
  public void delete(String ownerLogin, String name, AuthenticatedAccount caller) {
    Repo repo;
    try {
      repo = requireAdmin(ownerLogin, name, caller).repo();
    } catch (ApiException e) {
      // The description's schema for this 403 has no "status".
      throw e.status() == HttpStatus.FORBIDDEN ? e.withoutStatusInBody() : e;
    }
    long id = repo.getId();
    repos.delete(repo);
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            deleteDirectory(id);
          }
        });
  }

  /** Records a push to the repository, and tells what moved ({@link RefsUpdated}). */
  @Transactional
  public void pushed(long repositoryId, AuthenticatedAccount caller, List<RefChange> changes) {
    repos.setPushedAt(repositoryId, Instant.now());
    if (!changes.isEmpty()) {
      events.publishEvent(new RefsUpdated(repositoryId, caller, List.copyOf(changes)));
    }
  }

  /** The same, for one ref. */
  @Transactional
  public void pushed(long repositoryId, AuthenticatedAccount caller, RefChange change) {
    pushed(repositoryId, caller, List.of(change));
  }

  /**
   * What the caller may do with the repository. Anonymous callers may read public ones. A
   * workflow's {@code GITHUB_TOKEN} may push to its run's repository, and read public ones. An
   * installation token has its permission on its repositories; an app's JWT reads public ones.
   */
  /**
   * {@code GET /user/repos}: the caller's own repositories, and those of their organisations. A
   * person's credential only: installations and workflows have no repositories of their own.
   */
  @Transactional(readOnly = true)
  public List<Visible> forUser(AuthenticatedAccount caller, boolean own, boolean organizations) {
    if (caller == null) {
      throw ApiException.requiresAuthentication();
    }
    if (!caller.personal()) {
      throw ApiException.forbidden("Resource not accessible by integration");
    }
    List<Account> owners = new ArrayList<>();
    if (own) {
      accounts.findById(caller.id()).ifPresent(owners::add);
    }
    if (organizations) {
      memberships.ofUser(caller.id()).forEach(m -> owners.add(m.getOrganization()));
    }
    return visible(repos.ownedBy(owners), caller);
  }

  /** {@code GET /orgs/{org}/repos}: the organisation's repositories the caller can see. */
  @Transactional(readOnly = true)
  public List<Visible> forOrganization(Account organization, AuthenticatedAccount caller) {
    return visible(repos.ownedBy(List.of(organization)), caller);
  }

  private List<Visible> visible(List<Repo> found, AuthenticatedAccount caller) {
    List<Visible> visible = new ArrayList<>();
    for (Repo repo : found) {
      RepoPermission permission = permission(repo, caller);
      if (permission != RepoPermission.NONE) {
        visible.add(new Visible(repo, permission));
      }
    }
    return visible;
  }

  @Transactional(readOnly = true)
  public RepoPermission permission(Repo repo, AuthenticatedAccount caller) {
    RepoPermission granted = RepoPermission.NONE;
    if (caller != null && caller.repositoryId() != null) {
      if (caller.repositoryId().equals(repo.getId())) {
        return RepoPermission.WRITE;
      }
    } else if (caller != null && caller.installation() != null) {
      if (caller.installation().repositoryIds().contains(repo.getId())) {
        return caller.installation().permission();
      }
    } else if (caller != null && caller.appId() == null) {
      Account owner = repo.getOwner();
      if (caller.siteAdmin() || owner.getId() == caller.id()) {
        granted = RepoPermission.ADMIN;
      } else if (owner.isOrganization()) {
        granted =
            memberships
                .find(owner, caller.id())
                .map(m -> m.isOwner() ? RepoPermission.ADMIN : RepoPermission.WRITE)
                .orElse(RepoPermission.NONE);
      }
    }
    if (granted == RepoPermission.NONE && !repo.isPrivate()) {
      return RepoPermission.READ;
    }
    return granted;
  }

  /**
   * A repository the caller administers. Without credentials {@code 401}; with less access {@code
   * 403}.
   */
  @Transactional(readOnly = true)
  public Visible requireAdmin(String ownerLogin, String name, AuthenticatedAccount caller) {
    Visible visible = get(ownerLogin, name, caller);
    if (!visible.permission().atLeast(RepoPermission.ADMIN)) {
      if (caller == null) {
        throw ApiException.requiresAuthentication();
      }
      throw ApiException.forbidden("Must have admin rights to Repository.");
    }
    return visible;
  }

  private void setDefaultBranch(Repo repo, String branch) {
    if (git.branch(repo.getId(), branch).isEmpty()) {
      throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "default_branch"));
    }
    git.setDefaultBranch(repo.getId(), branch);
  }

  private void save(Repo repo) {
    try {
      repos.save(repo);
    } catch (DuplicateKeyException e) {
      throw ApiException.validationFailed(
          FieldError.custom(RESOURCE, "name", "name already exists on this account"));
    }
  }

  private void deleteDirectory(long id) {
    try {
      git.delete(id);
    } catch (UncheckedIOException e) {
      // The startup sweep removes it later.
      log.warn("Couldn't delete the directory of repository {}", id, e);
    }
  }

  /**
   * GitHub's rule for names: letters, digits, {@code -}, {@code _} and {@code .}; anything else
   * becomes {@code -} ({@code "my repo"} is {@code my-repo}). {@code .} and {@code ..} aren't
   * names. Names ending in {@code .git} aren't allowed in hubstitute, so that clone URLs stay
   * unambiguous (they may leave out the {@code .git}).
   */
  static String normalizedName(String requested) {
    String name = NOT_ALLOWED_IN_NAME.matcher(requested).replaceAll("-");
    if (name.isEmpty()
        || name.equals(".")
        || name.equals("..")
        || name.length() > Repo.MAX_NAME_LENGTH
        || name.toLowerCase(Locale.ROOT).endsWith(".git")) {
      throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "name"));
    }
    return name;
  }

  private static void validate(Repo repo) {
    if (repo.getDescription() != null
        && repo.getDescription().length() > Repo.MAX_DESCRIPTION_LENGTH) {
      throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "description"));
    }
    String homepage = repo.getHomepage();
    if (homepage != null && (homepage.length() > Repo.MAX_HOMEPAGE_LENGTH || !isUri(homepage))) {
      throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "homepage"));
    }
  }

  private static boolean isUri(String value) {
    try {
      new URI(value);
      return true;
    } catch (URISyntaxException e) {
      return false;
    }
  }

  private static void requireCaller(AuthenticatedAccount caller) {
    if (caller == null) {
      throw ApiException.requiresAuthentication();
    }
  }
}
