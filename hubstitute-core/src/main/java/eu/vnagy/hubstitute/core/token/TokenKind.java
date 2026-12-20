package eu.vnagy.hubstitute.core.token;

/** How a token came to be: each kind is listed and deleted through its own endpoints. */
public enum TokenKind {
  /** {@code POST /authorizations}: a user's own token. */
  AUTHORIZATION,
  /** {@code POST /admin/users/{username}/authorizations}: a site admin's token for a user. */
  IMPERSONATION,
  /** A workflow run's {@code GITHUB_TOKEN}: for its repository only, while the run runs. */
  WORKFLOW,
  /** A GitHub App installation's token: its bot's, for an hour (DESIGN.md §5). */
  INSTALLATION
}
