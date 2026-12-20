package eu.vnagy.hubstitute.core.actions.secrets;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.repo.Repo;

/** Whose secrets and variables: a repository's, or an organisation's. Exactly one is set. */
public record Scope(Repo repository, Account organization) {

  public static Scope of(Repo repository) {
    return new Scope(repository, null);
  }

  public static Scope of(Account organization) {
    return new Scope(null, organization);
  }

  boolean isOrganization() {
    return organization != null;
  }
}
