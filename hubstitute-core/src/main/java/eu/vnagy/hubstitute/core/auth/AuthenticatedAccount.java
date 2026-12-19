package eu.vnagy.hubstitute.core.auth;

/** The principal of an authenticated request. */
/**
 * Who a request comes from.
 *
 * @param repositoryId for a workflow's {@code GITHUB_TOKEN}, the only repository it works for (its
 *     run's), beyond reading public ones; {@code null} for every other credential
 */
public record AuthenticatedAccount(long id, String login, boolean siteAdmin, Long repositoryId) {

  public AuthenticatedAccount(long id, String login, boolean siteAdmin) {
    this(id, login, siteAdmin, null);
  }
}
