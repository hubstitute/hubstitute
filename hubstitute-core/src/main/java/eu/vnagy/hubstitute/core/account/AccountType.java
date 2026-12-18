package eu.vnagy.hubstitute.core.account;

/** GitHub's account types. Users and organisations share one ID space, as on GitHub. */
public enum AccountType {
  USER("User"),
  ORGANIZATION("Organization");

  private final String gitHubName;

  AccountType(String gitHubName) {
    this.gitHubName = gitHubName;
  }

  /** The value of the {@code type} property in GitHub's representations. */
  public String gitHubName() {
    return gitHubName;
  }
}
