package eu.vnagy.hubstitute.core.account;

/** GitHub's account types. Users and organisations share one ID space, as on GitHub. */
public enum AccountType {
  USER("User"),
  ORGANIZATION("Organization"),
  /** A GitHub App's bot, {@code <slug>[bot]}: what its installation tokens act as. */
  BOT("Bot");

  private final String gitHubName;

  AccountType(String gitHubName) {
    this.gitHubName = gitHubName;
  }

  /** The value of the {@code type} property in GitHub's representations. */
  public String gitHubName() {
    return gitHubName;
  }
}
