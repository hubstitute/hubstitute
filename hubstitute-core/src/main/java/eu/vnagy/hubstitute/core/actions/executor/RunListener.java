package eu.vnagy.hubstitute.core.actions.executor;

/**
 * What an executor reports about a run; hubstitute's run state machine follows it (DESIGN.md §8).
 * Jobs are named by a key of the executor's choosing, unique in the run; steps are numbered from 1
 * in their job. Calls for one run come one at a time, in order.
 */
public interface RunListener {

  /** The run goes {@code in_progress}. */
  void runStarted();

  void jobStarted(String job, String name);

  void stepStarted(String job, int number, String name);

  void stepCompleted(String job, int number, Conclusion conclusion);

  /** Appends to the job's log. */
  void log(String job, String text);

  void jobCompleted(String job, Conclusion conclusion);

  /**
   * The run is {@code completed}. Jobs and steps that didn't complete get the same conclusion, or
   * {@code cancelled} if the run is.
   */
  void runCompleted(Conclusion conclusion);
}
