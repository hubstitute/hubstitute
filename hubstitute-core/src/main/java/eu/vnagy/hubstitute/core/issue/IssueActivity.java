package eu.vnagy.hubstitute.core.issue;

import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import java.util.Map;

/**
 * Something that happened to an issue or one of its comments, as a webhook event would tell it:
 * published (as a Spring application event) in the transaction that made the change, so that
 * workflows can be triggered by it (DESIGN.md §8).
 *
 * @param event {@code issues} or {@code issue_comment}
 * @param action the activity type, e.g. {@code opened}, {@code edited}, {@code created}
 * @param comment the comment, for {@code issue_comment}; {@code null} otherwise
 * @param label the label, for {@code labeled} and {@code unlabeled}; {@code null} otherwise
 * @param changes for {@code edited}: what changed ({@code title}, {@code body}), and from what
 * @param caller who caused it
 */
public record IssueActivity(
    String event,
    String action,
    Issue issue,
    IssueComment comment,
    Label label,
    Map<String, String> changes,
    AuthenticatedAccount caller) {

  public static final String ISSUES = "issues";
  public static final String ISSUE_COMMENT = "issue_comment";
}
