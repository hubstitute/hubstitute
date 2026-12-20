package eu.vnagy.hubstitute.core.actions;

import eu.vnagy.hubstitute.core.issue.IssueActivity;
import eu.vnagy.hubstitute.core.issue.IssueRepresentations;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The {@code issues} and {@code issue_comment} triggers (DESIGN.md §8): runs started, in the
 * transaction of the change, with the webhook payload GitHub would send. As on GitHub, what a
 * workflow's {@code GITHUB_TOKEN} does starts no runs, so that workflows can't trigger themselves.
 */
@Component
class IssueTriggers {

  private final WorkflowRuns runs;
  private final IssueRepresentations representations;
  private final JsonMapper json;

  IssueTriggers(WorkflowRuns runs, IssueRepresentations representations, JsonMapper json) {
    this.runs = runs;
    this.representations = representations;
    this.json = json;
  }

  @EventListener
  void on(IssueActivity activity) {
    if (activity.caller().repositoryId() != null) {
      return;
    }
    ObjectNode payload = json.createObjectNode();
    payload.put("action", activity.action());
    if (!activity.changes().isEmpty()) {
      ObjectNode changes = payload.putObject("changes");
      activity.changes().forEach((field, from) -> changes.putObject(field).put("from", from));
    }
    payload.set("issue", json.valueToTree(representations.issue(activity.issue())));
    if (activity.label() != null) {
      payload.set("label", json.valueToTree(representations.label(activity.label())));
    }
    if (activity.comment() != null) {
      payload.set("comment", json.valueToTree(representations.comment(activity.comment())));
    }
    runs.trigger(
        activity.issue().getRepository(),
        activity.event(),
        activity.action(),
        null,
        activity.caller().id(),
        payload);
  }
}
