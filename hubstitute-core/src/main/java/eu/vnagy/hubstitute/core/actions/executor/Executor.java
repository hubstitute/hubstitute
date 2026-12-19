package eu.vnagy.hubstitute.core.actions.executor;

/**
 * Runs workflow runs (DESIGN.md §8). hubstitute finds exactly one implementation with {@link
 * java.util.ServiceLoader}; with none, runs stay {@code queued}, as on GitHub when no runner picks
 * them up.
 *
 * <p>An executor owns no state: it reports what happens through the {@link RunListener} it's given,
 * and never writes to the database.
 */
public interface Executor {

  /**
   * A short name, e.g. {@code act}; its admin endpoints go under {@code /_hubstitute/executors/}.
   */
  String id();

  /** Called once, before the first run. */
  default void initialize(ExecutorContext context) {}

  /**
   * Starts a run, and returns soon: the run goes on in the background. Every run ends with {@link
   * RunListener#runCompleted}, whatever happens.
   */
  void start(RunRequest run, RunListener listener);

  /**
   * Asks a started run to stop. The executor then reports it completed, {@link
   * Conclusion#CANCELLED}. Runs it doesn't know (any more) are ignored.
   */
  void cancel(long runId);

  /** Stops whatever still runs, when hubstitute shuts down. */
  default void close() {}
}
