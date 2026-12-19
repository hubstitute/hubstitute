package eu.vnagy.hubstitute.core.actions.executor;

import java.util.Locale;

/** How a run, a job or a step ended. */
public enum Conclusion {
  SUCCESS,
  FAILURE,
  CANCELLED,
  SKIPPED,
  TIMED_OUT;

  /** The name in GitHub's API: {@code success}, {@code timed_out}, … */
  public String gitHubName() {
    return name().toLowerCase(Locale.ROOT);
  }
}
