package eu.vnagy.hubstitute.core.pull;

import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import java.util.Map;

/**
 * Something happened to a pull request, as GitHub's {@code pull_request} webhook event has it
 * (DESIGN.md §8): published in the transaction of the change.
 *
 * @param action {@code opened}, {@code synchronize}, {@code edited}, {@code closed}, {@code
 *     reopened}
 * @param before for {@code synchronize}, where the head was; {@code null} otherwise
 * @param after for {@code synchronize}, where it is; {@code null} otherwise
 * @param changes for {@code edited}, the fields that changed, with their old values
 * @param mergeSha the merge commit, {@code refs/pull/N/merge}; {@code null} on conflicts
 */
public record PullRequestActivity(
    PullRequest pullRequest,
    String action,
    AuthenticatedAccount caller,
    String before,
    String after,
    Map<String, String> changes,
    String mergeSha) {}
