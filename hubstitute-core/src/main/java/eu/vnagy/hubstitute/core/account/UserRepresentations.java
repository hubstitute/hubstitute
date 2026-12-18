package eu.vnagy.hubstitute.core.account;

import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.github.model.PrivateUser;
import eu.vnagy.hubstitute.core.github.model.PublicUser;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import org.springframework.stereotype.Component;

/**
 * Turns accounts into GitHub's user representations.
 *
 * <p>Properties hubstitute doesn't model yet are constant: counts are 0, profile fields are null.
 * Counts become real as the features behind them arrive (repositories in phase 3).
 */
@Component
public class UserRepresentations {

  private final ApiUrls urls;

  public UserRepresentations(ApiUrls urls) {
    this.urls = urls;
  }

  /** The authenticated user's own view ({@code GET /user}). */
  public PrivateUser privateUser(Account account) {
    String user = "/users/" + account.getLogin();
    return new PrivateUser(
        account.getLogin(),
        account.getId(),
        "private",
        nodeId(account),
        avatarUrl(account),
        "",
        urls.apiUri(user),
        urls.htmlUri("/" + account.getLogin()),
        urls.apiUri(user + "/followers"),
        urls.api(user + "/following{/other_user}"),
        urls.api(user + "/gists{/gist_id}"),
        urls.api(user + "/starred{/owner}{/repo}"),
        urls.apiUri(user + "/subscriptions"),
        urls.apiUri(user + "/orgs"),
        urls.apiUri(user + "/repos"),
        urls.api(user + "/events{/privacy}"),
        urls.apiUri(user + "/received_events"),
        account.getType().gitHubName(),
        account.isSiteAdmin(),
        account.getName(),
        null,
        "",
        null,
        account.getEmail(),
        null,
        null,
        null,
        null,
        0,
        0,
        0,
        0,
        timestamp(account.getCreatedAt()),
        timestamp(account.getUpdatedAt()),
        0,
        0,
        0,
        0,
        0,
        false,
        null,
        null,
        null);
  }

  /**
   * Anyone's view of a user ({@code GET /users/{username}}). The email address stays private:
   * hubstitute has no "public email" setting.
   */
  public PublicUser publicUser(Account account) {
    String user = "/users/" + account.getLogin();
    return new PublicUser(
        account.getLogin(),
        account.getId(),
        "public",
        nodeId(account),
        avatarUrl(account),
        "",
        urls.apiUri(user),
        urls.htmlUri("/" + account.getLogin()),
        urls.apiUri(user + "/followers"),
        urls.api(user + "/following{/other_user}"),
        urls.api(user + "/gists{/gist_id}"),
        urls.api(user + "/starred{/owner}{/repo}"),
        urls.apiUri(user + "/subscriptions"),
        urls.apiUri(user + "/orgs"),
        urls.apiUri(user + "/repos"),
        urls.api(user + "/events{/privacy}"),
        urls.apiUri(user + "/received_events"),
        account.getType().gitHubName(),
        account.isSiteAdmin(),
        account.getName(),
        null,
        "",
        null,
        null,
        null,
        null,
        null,
        null,
        0,
        0,
        0,
        0,
        timestamp(account.getCreatedAt()),
        timestamp(account.getUpdatedAt()),
        null,
        null,
        null,
        null,
        null,
        null);
  }

  /**
   * An opaque, stable ID derived from type and ID. This is GitHub's legacy node ID format
   * (observed): Base64 of {@code "04:User" + id}.
   */
  static String nodeId(Account account) {
    String typeName = account.getType().gitHubName();
    String raw = "%02d:%s%d".formatted(typeName.length(), typeName, account.getId());
    return Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
  }

  /** hubstitute serves no avatars yet (DESIGN.md §13); the URL is stable and well-formed. */
  private java.net.URI avatarUrl(Account account) {
    return urls.apiUri("/_hubstitute/avatars/u/" + account.getId());
  }

  /** GitHub's timestamps: UTC, whole seconds. */
  private static OffsetDateTime timestamp(Instant instant) {
    return instant.truncatedTo(ChronoUnit.SECONDS).atOffset(ZoneOffset.UTC);
  }
}
