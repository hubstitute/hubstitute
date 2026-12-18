package eu.vnagy.hubstitute.core.repo;

/** Who may see a repository. GitHub's {@code internal} needs an enterprise, so it isn't here. */
public enum RepoVisibility {
  PUBLIC("public"),
  PRIVATE("private");

  private final String gitHubName;

  RepoVisibility(String gitHubName) {
    this.gitHubName = gitHubName;
  }

  /** The value of the {@code visibility} property in GitHub's representations. */
  public String gitHubName() {
    return gitHubName;
  }
}
