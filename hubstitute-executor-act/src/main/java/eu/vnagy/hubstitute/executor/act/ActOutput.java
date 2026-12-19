package eu.vnagy.hubstitute.executor.act;

import eu.vnagy.hubstitute.core.actions.executor.Conclusion;
import eu.vnagy.hubstitute.core.actions.executor.RunListener;
import java.util.HashMap;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns act's {@code --json} output, a JSON object per line, into job and step transitions and
 * logs.
 *
 * <p>Steps are numbered as GitHub numbers them: {@code Set up job} is 1, the workflow's steps
 * follow (act's step {@code i}, from 0, is {@code i + 2}), and {@code Complete job} is last. Steps
 * of composite actions, and their pre and post stages, only go into the log.
 */
final class ActOutput {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final int SET_UP = 1;
  private static final String STEP_START = "⭐ Run Main ";

  private final RunListener listener;
  private final String workflowName;
  private final Map<String, Job> jobs = new HashMap<>();
  private boolean started;
  private boolean failed;

  private static final class Job {
    int lastStep = SET_UP;
    boolean setUpCompleted;
    boolean completed;
  }

  ActOutput(RunListener listener, String workflowName) {
    this.listener = listener;
    this.workflowName = workflowName;
  }

  /** Whether a job or a step failed. */
  boolean failed() {
    return failed;
  }

  void line(String line) {
    JsonNode event;
    try {
      event = JSON.readTree(line);
    } catch (JacksonException notJson) {
      return;
    }
    String key = event.path("jobID").asString(null);
    if (!event.isObject() || key == null || key.isEmpty()) {
      return;
    }
    Job job = jobs.get(key);
    if (job == null) {
      job = start(key, event.path("job").asString(key));
    }
    if (job.completed) {
      return;
    }
    String message = event.path("msg").asString("");
    log(key, event.path("time").asString(""), message);

    JsonNode stepId = event.path("stepID");
    boolean main = "Main".equals(event.path("stage").asString(""));
    if (main && stepId.isArray() && stepId.size() == 1) {
      int number = stepNumber(stepId.get(0).asString());
      if (number > 0) {
        if (message.startsWith(STEP_START) && number > job.lastStep) {
          completeSetUp(key, job);
          listener.stepStarted(key, number, message.substring(STEP_START.length()).strip());
          job.lastStep = number;
        }
        String result = event.path("stepResult").asString(null);
        if (result != null) {
          listener.stepCompleted(key, number, conclusion(result));
        }
      }
    }
    String jobResult = event.path("jobResult").asString(null);
    if (jobResult != null) {
      completeSetUp(key, job);
      int complete = job.lastStep + 1;
      listener.stepStarted(key, complete, "Complete job");
      listener.stepCompleted(key, complete, Conclusion.SUCCESS);
      listener.jobCompleted(key, conclusion(jobResult));
      job.completed = true;
    }
  }

  private Job start(String key, String qualifiedName) {
    if (!started) {
      listener.runStarted();
      started = true;
    }
    // act names jobs "<workflow name>/<job name>".
    String prefix = workflowName + "/";
    String name =
        qualifiedName.startsWith(prefix) ? qualifiedName.substring(prefix.length()) : qualifiedName;
    listener.jobStarted(key, name);
    listener.stepStarted(key, SET_UP, "Set up job");
    Job job = new Job();
    jobs.put(key, job);
    return job;
  }

  private void completeSetUp(String key, Job job) {
    if (!job.setUpCompleted) {
      listener.stepCompleted(key, SET_UP, Conclusion.SUCCESS);
      job.setUpCompleted = true;
    }
  }

  private void log(String key, String time, String message) {
    String text = message.endsWith("\n") ? message.substring(0, message.length() - 1) : message;
    StringBuilder log = new StringBuilder();
    for (String line : text.split("\n", -1)) {
      log.append(time).append(' ').append(line).append('\n');
    }
    listener.log(key, log.toString());
  }

  private Conclusion conclusion(String result) {
    Conclusion conclusion =
        switch (result) {
          case "success" -> Conclusion.SUCCESS;
          case "skipped" -> Conclusion.SKIPPED;
          case "cancelled" -> Conclusion.CANCELLED;
          default -> Conclusion.FAILURE;
        };
    if (conclusion == Conclusion.FAILURE) {
      failed = true;
    }
    return conclusion;
  }

  private static int stepNumber(String actStep) {
    try {
      return Integer.parseInt(actStep) + 2;
    } catch (NumberFormatException e) {
      return -1;
    }
  }
}
