package eu.vnagy.hubstitute.core.app;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.account.AccountRepository;
import eu.vnagy.hubstitute.core.account.AccountType;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.RepoPermission;
import eu.vnagy.hubstitute.core.repo.RepoRepository;
import eu.vnagy.hubstitute.core.token.Tokens;
import java.security.KeyPair;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * GitHub Apps, their installations and installation tokens (DESIGN.md §5, "GitHub Apps").
 *
 * <p>Site admins register and install apps over the admin API. An app authenticates with its JWT
 * ({@link AppJwtAuthentication}) to see itself and its installations and to mint installation
 * tokens: for an hour, as its bot, for the installation's repositories and permissions or fewer.
 */
@Service
public class Apps {

  /** How long installation tokens last: an hour, as on GitHub. */
  static final Duration TOKEN_LIFETIME = Duration.ofHours(1);

  private static final String JWT_NEEDED = "A JSON web token could not be decoded";
  private static final List<String> LEVELS = List.of("read", "write", "admin");
  private static final TypeReference<Map<String, String>> PERMISSIONS = new TypeReference<>() {};
  private static final String RESOURCE = "Integration";

  private final SecureRandom random = new SecureRandom();
  private final AppRepository apps;
  private final AccountRepository accounts;
  private final RepoRepository repos;
  private final Tokens tokens;
  private final JsonMapper json;

  public Apps(
      AppRepository apps,
      AccountRepository accounts,
      RepoRepository repos,
      Tokens tokens,
      JsonMapper json) {
    this.apps = apps;
    this.accounts = accounts;
    this.repos = repos;
    this.tokens = tokens;
    this.json = json;
  }

  /** A registered app, and its private key if hubstitute made it. */
  public record Registered(App app, String pem) {}

  /** A minted token: the secret, and what it may do where. */
  public record Minted(
      String token,
      Instant expiresAt,
      Installation installation,
      Map<String, String> permissions,
      boolean narrowed,
      List<Repo> repositories) {}

  /**
   * {@code POST /_hubstitute/apps}: {@code name} and {@code owner} (a user's or organisation's
   * login) are required; {@code permissions} maps GitHub's permission names to {@code read}, {@code
   * write} or {@code admin}. With {@code public_key} (PEM), the app keeps its own private key;
   * without, hubstitute makes a key pair and answers the private key once, as {@code pem}.
   */
  @Transactional
  public Registered register(JsonNode body) {
    requireObject(body);
    String name = text(body, "name");
    if (name == null || name.isBlank()) {
      throw ApiException.validationFailed(FieldError.missing(RESOURCE, "name"));
    }
    String ownerLogin = text(body, "owner");
    if (ownerLogin == null) {
      throw ApiException.validationFailed(FieldError.missing(RESOURCE, "owner"));
    }
    Account owner =
        accounts
            .findByLogin(ownerLogin)
            .filter(account -> account.getType() != AccountType.BOT)
            .orElseThrow(() -> invalid("owner"));
    Map<String, String> permissions = permissions(body.path("permissions"), "permissions");
    String slug = slug(name);
    if (slug.isEmpty() || slug.length() > 34) {
      throw invalid("name");
    }
    if (apps.nameOrSlugTaken(name, slug)) {
      throw ApiException.validationFailed(FieldError.alreadyExists(RESOURCE, "name"));
    }
    String publicKey;
    String pem = null;
    String given = text(body, "public_key");
    if (given != null) {
      publicKey = AppKeys.parsePublicPem(given);
      if (publicKey == null) {
        throw invalid("public_key");
      }
    } else {
      KeyPair keys = AppKeys.generate();
      publicKey = AppKeys.stored(keys.getPublic());
      pem = AppKeys.pkcs1Pem(keys);
    }
    Account bot = new Account(AccountType.BOT, slug + "[bot]");
    accounts.save(bot);
    App app =
        new App(
            slug,
            name,
            "Iv23" + randomString(16),
            text(body, "description"),
            owner,
            bot,
            publicKey,
            json.writeValueAsString(permissions));
    apps.save(app);
    return new Registered(app, pem);
  }

  /**
   * {@code POST /_hubstitute/apps/{slug}/installations}: on {@code account}, for all of its
   * repositories ({@code repository_selection: all}, the default) or for {@code repositories}.
   */
  @Transactional
  public Installation install(String slug, JsonNode body) {
    App app = apps.bySlug(slug).orElseThrow(ApiException::notFound);
    requireObject(body);
    String login = text(body, "account");
    Account account =
        Optional.ofNullable(login)
            .flatMap(accounts::findByLogin)
            .filter(a -> a.getType() != AccountType.BOT)
            .orElseThrow(() -> invalid("account"));
    if (apps.installation(app, account).isPresent()) {
      throw ApiException.validationFailed(FieldError.alreadyExists("Installation", "account"));
    }
    String selection = Optional.ofNullable(text(body, "repository_selection")).orElse("all");
    if (!selection.equals("all") && !selection.equals("selected")) {
      throw invalid("repository_selection");
    }
    List<Repo> selected = new ArrayList<>();
    if (selection.equals("selected")) {
      for (JsonNode name : body.path("repositories")) {
        selected.add(
            repos
                .find(account.getLogin(), name.asString())
                .orElseThrow(() -> invalid("repositories")));
      }
    }
    Installation installation = new Installation(app, account, selection.equals("all"), selected);
    apps.save(installation);
    return installation;
  }

  /** {@code apps/get-authenticated} */
  @Transactional(readOnly = true)
  public App app(AuthenticatedAccount caller) {
    return apps.find(requireApp(caller)).orElseThrow(ApiException::notFound);
  }

  @Transactional(readOnly = true)
  public int installationCount(App app) {
    return apps.installationCount(app);
  }

  /** {@code apps/list-installations} */
  @Transactional(readOnly = true)
  public List<Installation> installations(AuthenticatedAccount caller) {
    return apps.installations(app(caller));
  }

  /** {@code apps/get-installation} */
  @Transactional(readOnly = true)
  public Installation installation(AuthenticatedAccount caller, String id) {
    App app = app(caller);
    return parse(id).flatMap(n -> apps.installation(app, n)).orElseThrow(ApiException::notFound);
  }

  /** {@code apps/get-org-installation}, {@code apps/get-user-installation} */
  @Transactional(readOnly = true)
  public Installation installationOn(AuthenticatedAccount caller, String login) {
    App app = app(caller);
    return accounts
        .findByLogin(login)
        .flatMap(account -> apps.installation(app, account))
        .orElseThrow(ApiException::notFound);
  }

  /** {@code apps/get-repo-installation}: the installation that covers the repository. */
  @Transactional(readOnly = true)
  public Installation installationFor(AuthenticatedAccount caller, String owner, String name) {
    App app = app(caller);
    Repo repo = repos.find(owner, name).orElseThrow(ApiException::notFound);
    return apps.installation(app, repo.getOwner())
        .filter(installation -> covers(installation, repo))
        .orElseThrow(ApiException::notFound);
  }

  /**
   * {@code apps/create-installation-access-token}: for the installation's repositories and
   * permissions, or fewer ({@code repositories}, {@code repository_ids}, {@code permissions}).
   */
  @Transactional
  public Minted mint(AuthenticatedAccount caller, String id, JsonNode body) {
    Installation installation = installation(caller, id);
    if (body != null && !body.isObject()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Problems parsing JSON");
    }
    JsonNode request = body == null ? json.createObjectNode() : body;
    List<Repo> covered = covered(installation);
    List<Repo> repositories = covered;
    boolean narrowed = false;
    if (request.has("repositories") || request.has("repository_ids")) {
      narrowed = true;
      repositories = new ArrayList<>();
      for (JsonNode name : request.path("repositories")) {
        repositories.add(
            covered.stream()
                .filter(repo -> repo.getName().equalsIgnoreCase(name.asString()))
                .findFirst()
                .orElseThrow(Apps::notAccessible));
      }
      for (JsonNode repoId : request.path("repository_ids")) {
        repositories.add(
            covered.stream()
                .filter(repo -> repo.getId() == repoId.asLong())
                .findFirst()
                .orElseThrow(Apps::notAccessible));
      }
    }
    Map<String, String> granted = installationPermissions(installation);
    Map<String, String> permissions = granted;
    if (request.has("permissions") && !request.get("permissions").isNull()) {
      permissions = permissions(request.get("permissions"), "permissions");
      for (Map.Entry<String, String> permission : permissions.entrySet()) {
        String has = granted.get(permission.getKey());
        if (has == null || LEVELS.indexOf(has) < LEVELS.indexOf(permission.getValue())) {
          throw ApiException.unprocessable(
              "The permissions requested are not granted to this installation.");
        }
      }
    }
    Instant expiresAt = Instant.now().plus(TOKEN_LIFETIME).truncatedTo(ChronoUnit.SECONDS);
    Tokens.CreatedToken created =
        tokens.createInstallationToken(
            installation.getApp().getBot(),
            installation.getId(),
            repositories.stream().map(Repo::getId).toList(),
            level(permissions).name(),
            expiresAt);
    return new Minted(
        created.secret(),
        expiresAt,
        installation,
        permissions,
        narrowed || !installation.isAllRepositories(),
        repositories);
  }

  /** {@code apps/revoke-installation-access-token}: the token it's called with. */
  @Transactional
  public void revoke(AuthenticatedAccount caller) {
    tokens.delete(requireInstallation(caller).tokenId());
  }

  /** What an installation token may access. */
  public record Accessible(Installation installation, List<Repo> repositories) {}

  /** {@code apps/list-repos-accessible-to-installation} */
  @Transactional(readOnly = true)
  public Accessible accessible(AuthenticatedAccount caller) {
    AuthenticatedAccount.Installation grant = requireInstallation(caller);
    Installation installation =
        apps.installation(grant.installationId()).orElseThrow(ApiException::notFound);
    return new Accessible(
        installation,
        covered(installation).stream()
            .filter(repo -> grant.repositoryIds().contains(repo.getId()))
            .toList());
  }

  public Map<String, String> installationPermissions(Installation installation) {
    return appPermissions(installation.getApp());
  }

  public Map<String, String> appPermissions(App app) {
    return json.readValue(app.getPermissions(), PERMISSIONS);
  }

  /**
   * What a token with these permissions may do in a repository: hubstitute has repository roles,
   * not GitHub's fine-grained permissions, so {@code administration: write} is admin, any other
   * {@code write} (or {@code admin}) push access, and the rest read access.
   */
  static RepoPermission level(Map<String, String> permissions) {
    String administration = permissions.getOrDefault("administration", "read");
    if (!administration.equals("read")) {
      return RepoPermission.ADMIN;
    }
    return permissions.values().stream().anyMatch(level -> !level.equals("read"))
        ? RepoPermission.WRITE
        : RepoPermission.READ;
  }

  private boolean covers(Installation installation, Repo repo) {
    return installation.isAllRepositories()
        ? repo.getOwner().getId().equals(installation.getAccount().getId())
        : installation.getRepositories().stream().anyMatch(r -> r.getId().equals(repo.getId()));
  }

  /** The installation's repositories, by name. */
  private List<Repo> covered(Installation installation) {
    return installation.isAllRepositories()
        ? apps.repositories(installation.getAccount())
        : installation.getRepositories().stream()
            .sorted(java.util.Comparator.comparing(Repo::getName))
            .toList();
  }

  private static long requireApp(AuthenticatedAccount caller) {
    if (caller == null || caller.appId() == null) {
      throw new ApiException(HttpStatus.UNAUTHORIZED, JWT_NEEDED);
    }
    return caller.appId();
  }

  private static AuthenticatedAccount.Installation requireInstallation(
      AuthenticatedAccount caller) {
    if (caller == null) {
      throw ApiException.requiresAuthentication();
    }
    if (caller.installation() == null) {
      throw ApiException.forbidden("This endpoint requires an installation access token.");
    }
    return caller.installation();
  }

  /** Permission names to levels; each level {@code read}, {@code write} or {@code admin}. */
  private static Map<String, String> permissions(JsonNode given, String field) {
    Map<String, String> permissions = new LinkedHashMap<>();
    if (given.isMissingNode() || given.isNull()) {
      return permissions;
    }
    if (!given.isObject()) {
      throw invalid(field);
    }
    for (Map.Entry<String, JsonNode> permission : given.properties()) {
      if (!permission.getValue().isString()
          || !LEVELS.contains(permission.getValue().stringValue())
          || !permission.getKey().matches("[a-z_]+")) {
        throw invalid(field);
      }
      permissions.put(permission.getKey(), permission.getValue().stringValue());
    }
    return permissions;
  }

  /** As GitHub makes slugs: lower case, with runs of other characters as one hyphen. */
  private static String slug(String name) {
    return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
  }

  private String randomString(int length) {
    String alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    StringBuilder out = new StringBuilder(length);
    for (int i = 0; i < length; i++) {
      out.append(alphabet.charAt(random.nextInt(alphabet.length())));
    }
    return out.toString();
  }

  private static ApiException notAccessible() {
    return ApiException.unprocessable(
        "There is at least one repository that does not exist or is not accessible to the parent"
            + " installation.");
  }

  private static ApiException invalid(String field) {
    return ApiException.validationFailed(FieldError.invalid(RESOURCE, field));
  }

  private static void requireObject(JsonNode body) {
    if (body == null || !body.isObject()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Problems parsing JSON");
    }
  }

  private static String text(JsonNode body, String field) {
    JsonNode node = body.path(field);
    if (node.isMissingNode() || node.isNull()) {
      return null;
    }
    if (!node.isString()) {
      throw invalid(field);
    }
    return node.stringValue();
  }

  private static Optional<Long> parse(String id) {
    try {
      return Optional.of(Long.parseLong(id));
    } catch (NumberFormatException e) {
      return Optional.empty();
    }
  }
}
