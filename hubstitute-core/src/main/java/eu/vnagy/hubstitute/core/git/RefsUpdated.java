package eu.vnagy.hubstitute.core.git;

import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import java.util.List;

/**
 * Refs moved, through git or the API (DESIGN.md §8, "push" and "pull_request" triggers): published
 * in the request that moved them, after they moved.
 */
public record RefsUpdated(
    long repositoryId, AuthenticatedAccount caller, List<RefChange> changes) {}
