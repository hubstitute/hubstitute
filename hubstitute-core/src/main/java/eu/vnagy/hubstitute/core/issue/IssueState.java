package eu.vnagy.hubstitute.core.issue;

import java.util.Locale;

/** Whether an issue is open or closed. */
public enum IssueState {
  OPEN,
  CLOSED;

  /** The name in GitHub's API: {@code open}, {@code closed}. */
  public String gitHubName() {
    return name().toLowerCase(Locale.ROOT);
  }
}
