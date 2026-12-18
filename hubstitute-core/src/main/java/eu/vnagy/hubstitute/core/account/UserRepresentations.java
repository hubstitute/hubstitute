package eu.vnagy.hubstitute.core.account;

import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.api.NodeIds;
import eu.vnagy.hubstitute.core.github.model.NullableSimpleUser;
import eu.vnagy.hubstitute.core.github.model.PrivateUser;
import eu.vnagy.hubstitute.core.github.model.PublicUser;
import eu.vnagy.hubstitute.core.github.model.ghes.SimpleUser;
import eu.vnagy.hubstitute.core.repo.RepoRepository;
import eu.vnagy.hubstitute.core.repo.RepoVisibility;
import java.net.URI;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;

/**
 * Turns accounts into GitHub's user representations. Organisations have them too: {@code GET
 * /users/{org}} answers with {@code "type": "Organization"}, as on GitHub.
 *
 * <p>Properties hubstitute doesn't model yet are constant: counts are 0, profile fields are null.
 * Counts become real as the features behind them arrive; repository counts are real.
 */
@Component
public class UserRepresentations {

  private final ApiUrls urls;
  private final RepoRepository repos;

  public UserRepresentations(ApiUrls urls, RepoRepository repos) {
    this.urls = urls;
    this.repos = repos;
  }

  /** How many repositories of this visibility the account owns. */
  public int repositories(Account account, RepoVisibility visibility) {
    return repos.count(account, visibility);
  }

  /** The URLs every user representation carries. */
  private record Links(
      URI avatar,
      URI url,
      URI html,
      URI followers,
      String following,
      String gists,
      String starred,
      URI subscriptions,
      URI organizations,
      URI repos,
      String events,
      URI receivedEvents) {}

  private Links links(Account account) {
    String user = "/users/" + account.getLogin();
    return new Links(
        avatarUrl(account),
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
        urls.apiUri(user + "/received_events"));
  }

  /** The authenticated user's own view ({@code GET /user}). */
  public PrivateUser privateUser(Account account) {
    Links l = links(account);
    return new PrivateUser(
        account.getLogin(),
        account.getId(),
        "private",
        nodeId(account),
        l.avatar(),
        "",
        l.url(),
        l.html(),
        l.followers(),
        l.following(),
        l.gists(),
        l.starred(),
        l.subscriptions(),
        l.organizations(),
        l.repos(),
        l.events(),
        l.receivedEvents(),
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
        repositories(account, RepoVisibility.PUBLIC),
        0,
        0,
        0,
        timestamp(account.getCreatedAt()),
        timestamp(account.getUpdatedAt()),
        0,
        repositories(account, RepoVisibility.PRIVATE),
        repositories(account, RepoVisibility.PRIVATE),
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
    Links l = links(account);
    return new PublicUser(
        account.getLogin(),
        account.getId(),
        "public",
        nodeId(account),
        l.avatar(),
        "",
        l.url(),
        l.html(),
        l.followers(),
        l.following(),
        l.gists(),
        l.starred(),
        l.subscriptions(),
        l.organizations(),
        l.repos(),
        l.events(),
        l.receivedEvents(),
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
        repositories(account, RepoVisibility.PUBLIC),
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

  /** The short form other resources embed, e.g. a membership's user. */
  public NullableSimpleUser simpleUser(Account account) {
    Links l = links(account);
    return new NullableSimpleUser(
        account.getName(),
        null,
        account.getLogin(),
        account.getId(),
        nodeId(account),
        l.avatar(),
        "",
        l.url(),
        l.html(),
        l.followers(),
        l.following(),
        l.gists(),
        l.starred(),
        l.subscriptions(),
        l.organizations(),
        l.repos(),
        l.events(),
        l.receivedEvents(),
        account.getType().gitHubName(),
        account.isSiteAdmin(),
        null,
        "public");
  }

  /** The short form, where it can't be {@code null} (a repository's owner). */
  public eu.vnagy.hubstitute.core.github.model.SimpleUser nonNullSimpleUser(Account account) {
    NullableSimpleUser u = simpleUser(account);
    return new eu.vnagy.hubstitute.core.github.model.SimpleUser(
        u.name(),
        u.email(),
        u.login(),
        u.id(),
        u.nodeId(),
        u.avatarUrl(),
        u.gravatarId(),
        u.url(),
        u.htmlUrl(),
        u.followersUrl(),
        u.followingUrl(),
        u.gistsUrl(),
        u.starredUrl(),
        u.subscriptionsUrl(),
        u.organizationsUrl(),
        u.reposUrl(),
        u.eventsUrl(),
        u.receivedEventsUrl(),
        u.type(),
        u.siteAdmin(),
        u.starredAt(),
        u.userViewType());
  }

  /** The short form, as GitHub Enterprise Server's description has it (same schema). */
  public SimpleUser ghesSimpleUser(Account account) {
    NullableSimpleUser u = simpleUser(account);
    return new SimpleUser(
        u.name(),
        u.email(),
        u.login(),
        u.id(),
        u.nodeId(),
        u.avatarUrl(),
        u.gravatarId(),
        u.url(),
        u.htmlUrl(),
        u.followersUrl(),
        u.followingUrl(),
        u.gistsUrl(),
        u.starredUrl(),
        u.subscriptionsUrl(),
        u.organizationsUrl(),
        u.reposUrl(),
        u.eventsUrl(),
        u.receivedEventsUrl(),
        u.type(),
        u.siteAdmin(),
        u.starredAt(),
        u.userViewType());
  }

  /** The same, for GitHub Enterprise Server's resources that embed a user (authorizations). */
  public eu.vnagy.hubstitute.core.github.model.ghes.NullableSimpleUser ghesNullableSimpleUser(
      Account account) {
    SimpleUser u = ghesSimpleUser(account);
    return new eu.vnagy.hubstitute.core.github.model.ghes.NullableSimpleUser(
        u.name(),
        u.email(),
        u.login(),
        u.id(),
        u.nodeId(),
        u.avatarUrl(),
        u.gravatarId(),
        u.url(),
        u.htmlUrl(),
        u.followersUrl(),
        u.followingUrl(),
        u.gistsUrl(),
        u.starredUrl(),
        u.subscriptionsUrl(),
        u.organizationsUrl(),
        u.reposUrl(),
        u.eventsUrl(),
        u.receivedEventsUrl(),
        u.type(),
        u.siteAdmin(),
        u.starredAt(),
        u.userViewType());
  }

  /** {@code "04:User" + id} or {@code "012:Organization" + id} (see {@link NodeIds}). */
  public static String nodeId(Account account) {
    return NodeIds.of(account.getType().gitHubName(), account.getId());
  }

  /** hubstitute serves no avatars yet (DESIGN.md §13); the URL is stable and well-formed. */
  public URI avatarUrl(Account account) {
    return urls.apiUri("/_hubstitute/avatars/u/" + account.getId());
  }

  /** GitHub's timestamps: UTC, whole seconds. */
  public static OffsetDateTime timestamp(Instant instant) {
    return instant.truncatedTo(ChronoUnit.SECONDS).atOffset(ZoneOffset.UTC);
  }
}
