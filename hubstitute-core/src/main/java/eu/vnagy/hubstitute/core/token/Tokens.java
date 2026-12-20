package eu.vnagy.hubstitute.core.token;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates hubstitute tokens and finds the token a request carries (DESIGN.md §5).
 *
 * <p>Tokens look like GitHub's OAuth tokens: {@code gho_} and 36 random letters and digits (about
 * 214 bits). GitHub's documented token prefixes tell them apart from JWTs.
 */
@Service
public class Tokens {

  public static final String PREFIX = "gho_";

  /** The prefix of workflow tokens, as GitHub's installation tokens have it. */
  public static final String WORKFLOW_PREFIX = "ghs_";

  /** GitHub's token prefixes: anything with one is a GitHub-style token, never a JWT. */
  private static final Pattern GITHUB_TOKEN = Pattern.compile("^(gh[a-z]_|github_pat_).*");

  private static final Pattern SCOPE = Pattern.compile("[A-Za-z0-9:_-]{1,100}");
  private static final String ALPHABET =
      "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
  private static final int RANDOM_LENGTH = 36;
  private static final String RESOURCE = "OauthAccess";

  private final SecureRandom random = new SecureRandom();
  private final AccessTokenRepository tokens;

  public Tokens(AccessTokenRepository tokens) {
    this.tokens = tokens;
  }

  /** A token as it's created: the only time the secret itself is known. */
  public record CreatedToken(AccessToken token, String secret) {}

  /** What describes a token, as the client sent it. All optional. */
  public record Description(List<String> scopes, String note, String noteUrl, String fingerprint) {}

  public static boolean looksLikeToken(String credentials) {
    return GITHUB_TOKEN.matcher(credentials).matches();
  }

  @Transactional
  public CreatedToken create(Account account, TokenKind kind, Description description) {
    List<String> scopes = description.scopes() == null ? List.of() : description.scopes();
    if (!scopes.stream().allMatch(scope -> scope != null && SCOPE.matcher(scope).matches())
        || String.join(" ", scopes).length() > 4000) {
      throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "scopes"));
    }
    checkLength("note", description.note(), 1024);
    checkLength("note_url", description.noteUrl(), 2048);
    checkLength("fingerprint", description.fingerprint(), 255);
    if (description.noteUrl() != null && !isAbsoluteUri(description.noteUrl())) {
      throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "note_url"));
    }

    String secret = PREFIX + randomString();
    AccessToken token =
        new AccessToken(account, kind, hash(secret), secret.substring(secret.length() - 8), scopes);
    token.setDescription(description.note(), description.noteUrl(), description.fingerprint());
    tokens.save(token);
    return new CreatedToken(token, secret);
  }

  /**
   * A workflow run's {@code GITHUB_TOKEN}: the actor's, for one repository only. It looks like
   * GitHub's ({@code ghs_}).
   */
  @Transactional
  public CreatedToken createWorkflowToken(Account actor, long repositoryId) {
    String secret = WORKFLOW_PREFIX + randomString();
    AccessToken token =
        new AccessToken(
            actor,
            TokenKind.WORKFLOW,
            hash(secret),
            secret.substring(secret.length() - 8),
            List.of());
    token.setRepositoryId(repositoryId);
    tokens.save(token);
    return new CreatedToken(token, secret);
  }

  /**
   * A GitHub App installation's token: its bot's, for these repositories, for an hour. It looks
   * like GitHub's ({@code ghs_}).
   */
  @Transactional
  public CreatedToken createInstallationToken(
      Account bot,
      long installationId,
      java.util.Collection<Long> repositoryIds,
      String permission,
      java.time.Instant expiresAt) {
    String secret = WORKFLOW_PREFIX + randomString();
    AccessToken token =
        new AccessToken(
            bot,
            TokenKind.INSTALLATION,
            hash(secret),
            secret.substring(secret.length() - 8),
            List.of());
    token.setInstallation(installationId, repositoryIds, permission, expiresAt);
    tokens.save(token);
    return new CreatedToken(token, secret);
  }

  /** Revokes a token, if it still exists. */
  @Transactional
  public void delete(long id) {
    tokens.delete(id);
  }

  @Transactional(readOnly = true)
  public Optional<AccessToken> find(String secret) {
    // An expired token is unknown, as on GitHub.
    return tokens
        .findByHash(hash(secret))
        .filter(token ->
            token.getExpiresAt() == null || token.getExpiresAt().isAfter(java.time.Instant.now()));
  }

  @Transactional
  public void deleteAll(Account account, TokenKind kind) {
    tokens.deleteAll(account, kind);
  }

  /** Hex SHA-256, GitHub's {@code hashed_token}. */
  static String hash(String secret) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("Every Java platform has SHA-256", e);
    }
  }

  private String randomString() {
    StringBuilder builder = new StringBuilder(RANDOM_LENGTH);
    for (int i = 0; i < RANDOM_LENGTH; i++) {
      builder.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
    }
    return builder.toString();
  }

  private static void checkLength(String field, String value, int max) {
    if (value != null && value.length() > max) {
      throw ApiException.validationFailed(FieldError.invalid(RESOURCE, field));
    }
  }

  private static boolean isAbsoluteUri(String value) {
    try {
      return new URI(value).isAbsolute();
    } catch (URISyntaxException e) {
      return false;
    }
  }
}
