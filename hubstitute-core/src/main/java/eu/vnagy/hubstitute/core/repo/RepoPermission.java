package eu.vnagy.hubstitute.core.repo;

/**
 * What a caller may do with a repository (DESIGN.md §5), from least to most. GitHub's {@code
 * triage} and {@code maintain} roles need teams or collaborators, which hubstitute doesn't have
 * yet.
 */
public enum RepoPermission {
  /** Not even read: the repository answers {@code 404}, as if it didn't exist. */
  NONE,
  READ,
  WRITE,
  ADMIN;

  public boolean atLeast(RepoPermission other) {
    return compareTo(other) >= 0;
  }
}
