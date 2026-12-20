package eu.vnagy.hubstitute.core.actions;

import eu.vnagy.hubstitute.core.actions.executor.Conclusion;
import eu.vnagy.hubstitute.core.actions.executor.RunListener;
import eu.vnagy.hubstitute.core.actions.executor.RunRequest;
import eu.vnagy.hubstitute.core.actions.secrets.ActionsValue;
import eu.vnagy.hubstitute.core.actions.secrets.SecretsAndVariables;
import eu.vnagy.hubstitute.core.token.Tokens;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The run state machine (DESIGN.md §8): what an executor reports, written down. Each report is a
 * transaction of its own. Reports for runs that are gone (their repository deleted) or already
 * completed are ignored, so that an executor can't move a run back.
 */
@Component
public class RunProgress {

  private static final Logger LOG = LoggerFactory.getLogger(RunProgress.class);

  private final WorkflowRepository workflows;
  private final Tokens tokens;
  private final SecretsAndVariables settings;
  private final SecureRandom random = new SecureRandom();

  public RunProgress(WorkflowRepository workflows, Tokens tokens, SecretsAndVariables settings) {
    this.workflows = workflows;
    this.tokens = tokens;
    this.settings = settings;
  }

  /**
   * A listener for one run, for its executor, that reports to {@code self}: the Spring bean, so
   * that each report is a transaction.
   */
  static RunListener listener(long runId, RunProgress self) {
    return new RunListener() {
      @Override
      public void runStarted() {
        self.runStarted(runId);
      }

      @Override
      public void jobStarted(String job, String name) {
        self.jobStarted(runId, job, name);
      }

      @Override
      public void stepStarted(String job, int number, String name) {
        self.stepStarted(runId, job, number, name);
      }

      @Override
      public void stepCompleted(String job, int number, Conclusion conclusion) {
        self.stepCompleted(runId, job, number, conclusion);
      }

      @Override
      public void log(String job, String text) {
        self.log(runId, job, text);
      }

      @Override
      public void jobCompleted(String job, Conclusion conclusion) {
        self.jobCompleted(runId, job, conclusion);
      }

      @Override
      public void runCompleted(Conclusion conclusion) {
        self.runCompleted(runId, conclusion);
      }
    };
  }

  /**
   * Readies a committed run for its executor: mints its {@code GITHUB_TOKEN}, and returns what the
   * executor gets. {@code null} if the run went away, or was cancelled, meanwhile.
   */
  @Transactional
  public RunRequest prepare(long runId, String workflow, String ref, String sha, URI server) {
    Optional<WorkflowRun> found = running(runId);
    if (found.isEmpty()) {
      return null;
    }
    WorkflowRun run = found.get();
    Tokens.CreatedToken token =
        tokens.createWorkflowToken(run.getActor(), run.getRepository().getId());
    run.setTokenId(token.token().getId());
    workflows.save(run);
    return WorkflowRuns.request(
        run,
        workflow,
        ref,
        sha,
        token.secret(),
        server,
        settings.forRun(run.getRepository(), ActionsValue.Kind.SECRET),
        settings.forRun(run.getRepository(), ActionsValue.Kind.VARIABLE));
  }

  @Transactional
  public void runStarted(long runId) {
    running(runId)
        .filter(run -> run.getStatus().equals(WorkflowRun.QUEUED))
        .ifPresent(run -> {
          run.start(Instant.now());
          workflows.save(run);
        });
  }

  @Transactional
  public void jobStarted(long runId, String key, String name) {
    running(runId)
        .filter(run -> workflows.job(run, key).isEmpty())
        .ifPresent(run -> {
          if (run.getStatus().equals(WorkflowRun.QUEUED)) {
            run.start(Instant.now());
            workflows.save(run);
          }
          byte[] token = new byte[20];
          random.nextBytes(token);
          workflows.save(
              new WorkflowJob(run, key, name, Instant.now(), HexFormat.of().formatHex(token)));
        });
  }

  @Transactional
  public void stepStarted(long runId, String key, int number, String name) {
    job(runId, key)
        .filter(job -> job.getSteps().stream().noneMatch(s -> s.getNumber() == number))
        .ifPresent(job -> workflows.save(new WorkflowStep(job, number, name, Instant.now())));
  }

  @Transactional
  public void stepCompleted(long runId, String key, int number, Conclusion conclusion) {
    job(runId, key).stream()
        .flatMap(job -> job.getSteps().stream())
        .filter(step -> step.getNumber() == number && !step.isCompleted())
        .forEach(step -> {
          step.complete(asCancelled(step.getJob().getRun(), conclusion), Instant.now());
          workflows.save(step);
        });
  }

  @Transactional
  public void log(long runId, String key, String text) {
    job(runId, key).ifPresent(job -> workflows.appendLog(job, text));
  }

  @Transactional
  public void jobCompleted(long runId, String key, Conclusion conclusion) {
    job(runId, key).ifPresent(job -> complete(job, asCancelled(job.getRun(), conclusion)));
  }

  /**
   * Completes the run, and what of it is still going: with the same conclusion, or {@code
   * cancelled} if the run is. Its {@code GITHUB_TOKEN} is revoked.
   */
  @Transactional
  public void runCompleted(long runId, Conclusion conclusion) {
    running(runId)
        .ifPresent(run ->
            complete(
                run,
                run.isCancelRequested()
                    ? Conclusion.CANCELLED.gitHubName()
                    : conclusion.gitHubName()));
  }

  /**
   * What a job or step that failed after the run was asked to stop counts as: {@code cancelled}, as
   * on GitHub, where stopping is what makes them fail.
   */
  private static String asCancelled(WorkflowRun run, Conclusion conclusion) {
    return run.isCancelRequested() && conclusion == Conclusion.FAILURE
        ? Conclusion.CANCELLED.gitHubName()
        : conclusion.gitHubName();
  }

  /** Completes a run that no executor will report on: one cancelled while queued. */
  public void complete(WorkflowRun run, String conclusion) {
    for (WorkflowJob job : workflows.jobs(run)) {
      if (!job.isCompleted()) {
        complete(job, conclusion);
      }
    }
    run.complete(conclusion);
    if (run.getTokenId() != null) {
      tokens.delete(run.getTokenId());
      run.setTokenId(null);
    }
    workflows.save(run);
  }

  private void complete(WorkflowJob job, String conclusion) {
    if (job.isCompleted()) {
      return;
    }
    Instant now = Instant.now();
    for (WorkflowStep step : job.getSteps()) {
      if (!step.isCompleted()) {
        step.complete(conclusion, now);
        workflows.save(step);
      }
    }
    job.complete(conclusion, now);
    workflows.save(job);
  }

  private Optional<WorkflowRun> running(long runId) {
    Optional<WorkflowRun> run = workflows.run(runId).filter(r -> !r.isCompleted());
    if (run.isEmpty()) {
      LOG.debug("Ignoring a report for run {}: gone or completed", runId);
    }
    return run;
  }

  private Optional<WorkflowJob> job(long runId, String key) {
    return running(runId).flatMap(run -> workflows.job(run, key)).filter(j -> !j.isCompleted());
  }
}
