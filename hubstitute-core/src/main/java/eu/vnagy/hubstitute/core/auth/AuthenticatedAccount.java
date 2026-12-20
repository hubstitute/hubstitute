package eu.vnagy.hubstitute.core.auth;

import eu.vnagy.hubstitute.core.repo.RepoPermission;
import java.util.Set;

/**
 * Who a request comes from.
 *
 * @param repositoryId for a workflow's {@code GITHUB_TOKEN}, the only repository it works for (its
 *     run's), beyond reading public ones; {@code null} for every other credential
 * @param installation for a GitHub App's installation token, what it may do; {@code null} otherwise
 * @param appId for a GitHub App's JWT, the app; {@code null} otherwise
 */
public record AuthenticatedAccount(
    long id,
    String login,
    boolean siteAdmin,
    Long repositoryId,
    Installation installation,
    Long appId) {

  /**
   * What an installation token may do (DESIGN.md §5, "GitHub Apps").
   *
   * @param tokenId the token's, so that it can revoke itself
   * @param repositoryIds the repositories it works for, beyond reading public ones
   * @param permission what it may do there
   */
  public record Installation(
      long tokenId, long installationId, Set<Long> repositoryIds, RepoPermission permission) {}

  public AuthenticatedAccount(long id, String login, boolean siteAdmin) {
    this(id, login, siteAdmin, null, null, null);
  }

  public AuthenticatedAccount(long id, String login, boolean siteAdmin, Long repositoryId) {
    this(id, login, siteAdmin, repositoryId, null, null);
  }

  /** Whether it's a person's own credential: no workflow token, no app or installation. */
  public boolean personal() {
    return repositoryId == null && installation == null && appId == null;
  }
}
