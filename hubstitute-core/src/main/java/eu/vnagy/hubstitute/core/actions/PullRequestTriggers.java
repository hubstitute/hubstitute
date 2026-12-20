package eu.vnagy.hubstitute.core.actions;

import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.pull.PullRequest;
import eu.vnagy.hubstitute.core.pull.PullRequestActivity;
import eu.vnagy.hubstitute.core.pull.PullRequestGit;
import eu.vnagy.hubstitute.core.pull.PullRequestRepresentations;
import eu.vnagy.hubstitute.core.pull.PullRequests;
import java.util.List;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The {@code pull_request} trigger (DESIGN.md §8): runs of the workflows in the pull request's
 * merge commit ({@code refs/pull/N/merge}) whose {@code types} and filters match, with GitHub's
 * payload. A pull request with conflicts has no merge commit, so it runs nothing, as on GitHub; nor
 * does what a workflow's {@code GITHUB_TOKEN} does.
 */
@Component
class PullRequestTriggers {

  /** What {@code pull_request} means without {@code types}, as GitHub documents it. */
  static final List<String> DEFAULT_TYPES = List.of("opened", "synchronize", "reopened");

  private final WorkflowRuns runs;
  private final PullRequests pullRequests;
  private final PullRequestRepresentations representations;
  private final PullRequestGit git;
  private final JsonMapper json;

  PullRequestTriggers(
      WorkflowRuns runs,
      PullRequests pullRequests,
      PullRequestRepresentations representations,
      PullRequestGit git,
      JsonMapper json) {
    this.runs = runs;
    this.pullRequests = pullRequests;
    this.representations = representations;
    this.git = git;
    this.json = json;
  }

  @EventListener
  void on(PullRequestActivity activity) {
    AuthenticatedAccount caller = activity.caller();
    if (caller == null || caller.repositoryId() != null || activity.mergeSha() == null) {
      return;
    }
    PullRequest pr = activity.pullRequest();
    long repositoryId = pr.getIssue().getRepository().getId();
    int number = pr.getIssue().getNumber();
    ObjectNode payload = json.createObjectNode();
    payload.put("action", activity.action());
    payload.put("number", number);
    if (activity.before() != null) {
      payload.put("before", activity.before());
      payload.put("after", activity.after());
    }
    if (!activity.changes().isEmpty()) {
      ObjectNode changes = payload.putObject("changes");
      activity
          .changes()
          .forEach((field, from) -> {
            if (field.equals("base")) {
              changes.putObject("base").putObject("ref").put("from", from);
            } else {
              changes.putObject(field).put("from", from);
            }
          });
    }
    payload.set(
        "pull_request", json.valueToTree(representations.pullRequest(pullRequests.eventView(pr))));
    runs.triggerAt(
        pr.getIssue().getRepository(),
        "pull_request",
        activity.action(),
        DEFAULT_TYPES,
        caller.id(),
        payload,
        new WorkflowRuns.RunHead(
            "refs/pull/" + number + "/merge",
            pr.getHeadRef(),
            pr.getHeadSha(),
            activity.mergeSha()),
        config ->
            WorkflowFilters.pullRequest(
                config,
                pr.getBaseRef(),
                () -> git.changedFiles(repositoryId, pr.getBaseSha(), pr.getHeadSha())),
        pr);
  }
}
