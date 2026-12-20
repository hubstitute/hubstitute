package eu.vnagy.hubstitute.core.actions.executor;

import java.net.URI;
import java.util.Map;

/**
 * A run for an executor to run.
 *
 * @param runAttempt counts the run's re-runs up from 1: {@code GITHUB_RUN_ATTEMPT}
 * @param repositoryId the repository's ID: stays when it's renamed or transferred
 * @param repository {@code owner/name}
 * @param workflowPath e.g. {@code .github/workflows/ci.yml}
 * @param workflow the workflow file's content at {@code headSha}
 * @param event e.g. {@code workflow_dispatch}
 * @param eventPayload the event, as GitHub's webhook payload has it (JSON)
 * @param ref the full ref the run is for, e.g. {@code refs/heads/main}: {@code GITHUB_REF}
 * @param headSha the run's {@code head_sha}: the commit pushed or dispatched, or a pull request's
 *     head
 * @param sha the commit to run, {@code GITHUB_SHA}: {@code headSha}, or a pull request's merge
 *     commit ({@code refs/pull/N/merge}), which a clone has only if it fetches that ref
 * @param inputs a dispatch's inputs, defaults included
 * @param actor the login of who started the run
 * @param token the run's {@code GITHUB_TOKEN}: works for the run's repository while it runs
 * @param serverUrl hubstitute's base URL: {@code GITHUB_SERVER_URL}, and where git is served
 * @param apiUrl {@code GITHUB_API_URL}
 * @param secrets the run's secrets, by name (the repository's winning over its organisation's),
 *     besides {@code GITHUB_TOKEN}; for the run only, never to be logged
 * @param variables the run's variables, by name, likewise
 */
public record RunRequest(
    long runId,
    int runNumber,
    int runAttempt,
    long repositoryId,
    String repository,
    String workflowPath,
    String workflow,
    String event,
    String eventPayload,
    String ref,
    String headSha,
    String sha,
    Map<String, String> inputs,
    String actor,
    String token,
    URI serverUrl,
    URI apiUrl,
    Map<String, String> secrets,
    Map<String, String> variables) {}
