package eu.vnagy.hubstitute.core.actions.secrets;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.actions.secrets.ActionsValue.Kind;
import eu.vnagy.hubstitute.core.actions.secrets.ActionsValue.Visibility;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.org.Organizations;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.RepoPermission;
import eu.vnagy.hubstitute.core.repo.Repos;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Actions secrets and variables of repositories and organisations.
 *
 * <p>A repository's are for those with admin rights to it, an organisation's for its owners (and
 * site admins); a workflow's {@code GITHUB_TOKEN} manages neither. Names are case-insensitive, and
 * kept upper case. Secrets come encrypted for the scope's public key (a libsodium sealed box), are
 * kept encrypted at rest, and their values are never returned.
 */
@Service
public class SecretsAndVariables {

  private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

  /** GitHub's limit for a value: 48 KB. */
  private static final int MAX_VALUE_BYTES = 48 * 1024;

  private final SecureRandom random = new SecureRandom();
  private final Repos repos;
  private final Organizations organizations;
  private final ActionsValueRepository values;
  private final SecretCipher cipher;

  public SecretsAndVariables(
      Repos repos,
      Organizations organizations,
      ActionsValueRepository values,
      SecretCipher cipher) {
    this.repos = repos;
    this.organizations = organizations;
    this.values = values;
    this.cipher = cipher;
  }

  /** A repository's, for those with admin rights to it. */
  @Transactional(readOnly = true)
  public Scope repository(String owner, String name, AuthenticatedAccount caller) {
    Repos.Visible visible = repos.get(owner, name, caller);
    if (caller == null) {
      throw ApiException.requiresAuthentication();
    }
    if (!visible.permission().atLeast(RepoPermission.ADMIN)) {
      throw ApiException.forbidden("Must have admin rights to Repository.");
    }
    return Scope.of(visible.repo());
  }

  /** An organisation's, for its owners, not for a workflow's {@code GITHUB_TOKEN}. */
  @Transactional(readOnly = true)
  public Scope organization(String login, AuthenticatedAccount caller) {
    Account org = organizations.get(login);
    if (caller == null) {
      throw ApiException.requiresAuthentication();
    }
    if (!organizations.canAdminister(org, caller)) {
      throw ApiException.forbidden("Must be an organization owner.");
    }
    return Scope.of(org);
  }

  /** The scope's key pair: made the first time it's asked for, then kept. */
  @Transactional
  public ActionsKeyPair keyPair(Scope scope) {
    return values
        .keyPair(scope)
        .orElseGet(() -> {
          SealedBox.KeyPair generated = SealedBox.generate();
          ActionsKeyPair pair =
              new ActionsKeyPair(
                  scope.repository(),
                  scope.organization(),
                  Long.toUnsignedString(random.nextLong() >>> 1),
                  Base64.getEncoder().encodeToString(generated.publicKey()),
                  cipher.encrypt(generated.privateKey()));
          values.save(pair);
          return pair;
        });
  }

  @Transactional(readOnly = true)
  public List<ActionsValue> list(Scope scope, Kind kind) {
    return values.values(scope, kind);
  }

  @Transactional(readOnly = true)
  public ActionsValue get(Scope scope, Kind kind, String name) {
    return values
        .value(scope, kind, name.toUpperCase(Locale.ROOT))
        .orElseThrow(ApiException::notFound);
  }

  /**
   * {@code create-or-update-*-secret}: whether it's new. The value must be sealed for the scope's
   * key.
   */
  @Transactional
  public boolean putSecret(Scope scope, String name, JsonNode body) {
    requireObject(body);
    String encrypted = string(body, "encrypted_value", "Secret", true);
    String keyId = string(body, "key_id", "Secret", true);
    String upper = validName(name, "Secret");
    ActionsKeyPair pair = keyPair(scope);
    byte[] sealed;
    try {
      sealed = Base64.getDecoder().decode(encrypted);
    } catch (IllegalArgumentException e) {
      sealed = new byte[0];
    }
    Optional<byte[]> plaintext =
        keyId.equals(pair.getKeyId())
            ? SealedBox.open(
                sealed,
                new SealedBox.KeyPair(
                    Base64.getDecoder().decode(pair.getPublicKey()),
                    cipher.decrypt(pair.getPrivateKey())))
            : Optional.empty();
    if (plaintext.isEmpty()) {
      throw ApiException.unprocessable("Bad request - could not decrypt the secret.");
    }
    checkSize(plaintext.get().length);
    Optional<ActionsValue> existing = values.value(scope, Kind.SECRET, upper);
    ActionsValue secret =
        existing.orElseGet(
            () -> new ActionsValue(Kind.SECRET, scope.repository(), scope.organization(), upper));
    secret.setValue(cipher.encrypt(plaintext.get()));
    if (scope.isOrganization()) {
      applyVisibility(scope, secret, body, "Secret", true);
    }
    values.save(secret);
    return existing.isEmpty();
  }

  /** {@code create-*-variable}: {@code 409} if the name is taken. */
  @Transactional
  public void createVariable(Scope scope, JsonNode body) {
    requireObject(body);
    String name = string(body, "name", "Variable", true);
    String value = string(body, "value", "Variable", true);
    String upper = validName(name, "Variable");
    if (values.value(scope, Kind.VARIABLE, upper).isPresent()) {
      throw ApiException.conflict("Already exists - Variable already exists");
    }
    checkSize(value.getBytes(StandardCharsets.UTF_8).length);
    ActionsValue variable =
        new ActionsValue(Kind.VARIABLE, scope.repository(), scope.organization(), upper);
    variable.setValue(value);
    if (scope.isOrganization()) {
      applyVisibility(scope, variable, body, "Variable", true);
    }
    values.save(variable);
  }

  /** {@code update-*-variable}: a new name, value or visibility, each optional. */
  @Transactional
  public void updateVariable(Scope scope, String name, JsonNode body) {
    requireObject(body);
    ActionsValue variable = get(scope, Kind.VARIABLE, name);
    String newName = string(body, "name", "Variable", false);
    String value = string(body, "value", "Variable", false);
    if (newName != null) {
      String upper = validName(newName, "Variable");
      if (!upper.equals(variable.getName())
          && values.value(scope, Kind.VARIABLE, upper).isPresent()) {
        throw ApiException.conflict("Already exists - Variable already exists");
      }
      variable.setName(upper);
    }
    if (value != null) {
      checkSize(value.getBytes(StandardCharsets.UTF_8).length);
      variable.setValue(value);
    }
    if (scope.isOrganization()) {
      applyVisibility(scope, variable, body, "Variable", false);
    }
    values.save(variable);
  }

  @Transactional
  public void delete(Scope scope, Kind kind, String name) {
    values.delete(get(scope, kind, name));
  }

  /** The repositories an organisation's secret or variable is for; {@code 409} if not selected. */
  @Transactional(readOnly = true)
  public List<Repo> selected(Scope scope, Kind kind, String name) {
    return selectable(scope, kind, name).getRepositories().stream()
        .sorted((a, b) -> Long.compare(a.getId(), b.getId()))
        .toList();
  }

  @Transactional
  public void setSelected(Scope scope, Kind kind, String name, JsonNode body) {
    ActionsValue value = selectable(scope, kind, name);
    requireObject(body);
    value.setRepositories(new ArrayList<>(repositoryIds(scope, body, kind)));
    values.save(value);
  }

  @Transactional
  public void addSelected(Scope scope, Kind kind, String name, long repositoryId) {
    ActionsValue value = selectable(scope, kind, name);
    Repo repo = organizationRepository(scope, repositoryId, kind);
    if (value.getRepositories().stream().noneMatch(r -> r.getId() == repositoryId)) {
      value.getRepositories().add(repo);
      values.save(value);
    }
  }

  @Transactional
  public void removeSelected(Scope scope, Kind kind, String name, long repositoryId) {
    ActionsValue value = selectable(scope, kind, name);
    organizationRepository(scope, repositoryId, kind);
    value.getRepositories().removeIf(r -> r.getId() == repositoryId);
    values.save(value);
  }

  /**
   * {@code list-repo-organization-*}: the secrets or variables of the organisation that owns the
   * repository, which the repository gets.
   */
  @Transactional(readOnly = true)
  public List<ActionsValue> organizationValuesFor(Scope repository, Kind kind) {
    Repo repo = repository.repository();
    if (!repo.getOwner().isOrganization()) {
      return List.of();
    }
    return values.values(Scope.of(repo.getOwner()), kind).stream()
        .filter(value -> reaches(value, repo))
        .toList();
  }

  /** What a run of the repository gets: secrets or variables by name, the repository's winning. */
  @Transactional(readOnly = true)
  public Map<String, String> forRun(Repo repo, Kind kind) {
    Map<String, String> result = new LinkedHashMap<>();
    for (ActionsValue value : organizationValuesFor(Scope.of(repo), kind)) {
      result.put(value.getName(), plain(value));
    }
    for (ActionsValue value : values.values(Scope.of(repo), kind)) {
      result.put(value.getName(), plain(value));
    }
    return result;
  }

  private String plain(ActionsValue value) {
    return value.getKind() == Kind.SECRET
        ? new String(cipher.decrypt(value.getValue()), StandardCharsets.UTF_8)
        : value.getValue();
  }

  private static boolean reaches(ActionsValue value, Repo repo) {
    return switch (value.getVisibility()) {
      case ALL -> true;
      case PRIVATE -> repo.isPrivate();
      case SELECTED ->
          value.getRepositories().stream().anyMatch(r -> r.getId().equals(repo.getId()));
    };
  }

  private ActionsValue selectable(Scope scope, Kind kind, String name) {
    ActionsValue value = get(scope, kind, name);
    if (value.getVisibility() != Visibility.SELECTED) {
      throw ApiException.conflict(
          "The visibility of the "
              + kind.name().toLowerCase(Locale.ROOT)
              + " is not set to 'selected'.");
    }
    return value;
  }

  /**
   * An organisation's {@code visibility} and {@code selected_repository_ids}: required on create.
   * Repositories are kept only for {@code selected}.
   */
  private void applyVisibility(
      Scope scope, ActionsValue value, JsonNode body, String resource, boolean required) {
    String given = string(body, "visibility", resource, required);
    if (given != null) {
      try {
        value.setVisibility(Visibility.valueOf(given.toUpperCase(Locale.ROOT)));
      } catch (IllegalArgumentException e) {
        throw ApiException.validationFailed(FieldError.invalid(resource, "visibility"));
      }
    }
    if (value.getVisibility() != Visibility.SELECTED) {
      value.setRepositories(new ArrayList<>());
    } else if (body.has("selected_repository_ids")) {
      value.setRepositories(new ArrayList<>(repositoryIds(scope, body, value.getKind())));
    }
  }

  private List<Repo> repositoryIds(Scope scope, JsonNode body, Kind kind) {
    String resource = resource(kind);
    JsonNode ids = body.path("selected_repository_ids");
    if (!ids.isArray()) {
      throw ApiException.validationFailed(FieldError.invalid(resource, "selected_repository_ids"));
    }
    List<Long> wanted = new ArrayList<>();
    for (JsonNode id : ids) {
      if (!id.isIntegralNumber()) {
        throw ApiException.validationFailed(
            FieldError.invalid(resource, "selected_repository_ids"));
      }
      wanted.add(id.asLong());
    }
    List<Repo> found =
        wanted.isEmpty() ? List.of() : values.repositories(scope.organization(), wanted);
    if (found.size() != wanted.stream().distinct().count()) {
      throw ApiException.validationFailed(FieldError.invalid(resource, "selected_repository_ids"));
    }
    return found;
  }

  private Repo organizationRepository(Scope scope, long repositoryId, Kind kind) {
    List<Repo> found = values.repositories(scope.organization(), List.of(repositoryId));
    if (found.isEmpty()) {
      throw ApiException.validationFailed(FieldError.invalid(resource(kind), "repository_id"));
    }
    return found.getFirst();
  }

  private static String resource(Kind kind) {
    return kind == Kind.SECRET ? "Secret" : "Variable";
  }

  /**
   * GitHub's rules for names: letters, digits and {@code _}, not first a digit, no {@code GITHUB_}.
   */
  private static String validName(String name, String resource) {
    if (!NAME.matcher(name).matches()) {
      throw ApiException.unprocessable(
          resource
              + " names can only contain alphanumeric characters ([a-z], [A-Z], [0-9]) or"
              + " underscores (_), and must not start with a number.");
    }
    String upper = name.toUpperCase(Locale.ROOT);
    if (upper.startsWith("GITHUB_")) {
      throw ApiException.unprocessable(resource + " names must not start with GITHUB_.");
    }
    return upper;
  }

  private static void checkSize(int bytes) {
    if (bytes > MAX_VALUE_BYTES) {
      throw ApiException.unprocessable("Values are limited to 48 KB.");
    }
  }

  private static void requireObject(JsonNode body) {
    if (body == null || !body.isObject()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Problems parsing JSON");
    }
  }

  /** A string property: {@code null} if absent and not required. */
  private static String string(JsonNode body, String field, String resource, boolean required) {
    JsonNode node = body.path(field);
    if (node.isMissingNode() || node.isNull()) {
      if (required) {
        throw ApiException.validationFailed(FieldError.missing(resource, field));
      }
      return null;
    }
    if (!node.isString()) {
      throw ApiException.validationFailed(FieldError.invalid(resource, field));
    }
    return node.stringValue();
  }
}
