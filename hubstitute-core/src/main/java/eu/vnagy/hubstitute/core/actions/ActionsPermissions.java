package eu.vnagy.hubstitute.core.actions;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.RepoRepository;
import eu.vnagy.hubstitute.core.repo.Repos;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * A repository's Actions permissions: whether Actions is enabled, and which actions may run. Only
 * {@code enabled} has an effect (see {@link WorkflowRuns}); {@code allowed_actions} and {@code
 * sha_pinning_required} are stored and returned. Both reading and changing them take admin rights.
 */
@Service
public class ActionsPermissions {

  /** What GitHub answers a dispatch or re-run with while Actions is disabled. */
  static final String DISABLED = "Actions has been disabled for this repository.";

  private static final String RESOURCE = "Repository";

  private static final Set<String> ALLOWED_ACTIONS = Set.of("all", "local_only", "selected");

  private final Repos repos;
  private final RepoRepository rows;

  public ActionsPermissions(Repos repos, RepoRepository rows) {
    this.repos = repos;
    this.rows = rows;
  }

  /** {@code actions/get-github-actions-permissions-repository} */
  @Transactional(readOnly = true)
  public Repo get(String owner, String name, AuthenticatedAccount caller) {
    return repos.requireAdmin(owner, name, caller).repo();
  }

  /**
   * {@code actions/set-github-actions-permissions-repository}: {@code enabled} is required, the
   * others keep their values when absent.
   */
  @Transactional
  public void set(String owner, String name, AuthenticatedAccount caller, JsonNode body) {
    Repo repo = repos.requireAdmin(owner, name, caller).repo();
    if (body == null || !body.isObject()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Problems parsing JSON");
    }
    Boolean enabled = bool(body, "enabled");
    if (enabled == null) {
      throw ApiException.validationFailed(FieldError.missing(RESOURCE, "enabled"));
    }
    JsonNode allowed = body.path("allowed_actions");
    if (!allowed.isMissingNode()
        && !(allowed.isString() && ALLOWED_ACTIONS.contains(allowed.stringValue()))) {
      throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "allowed_actions"));
    }
    Boolean shaPinning = bool(body, "sha_pinning_required");
    repo.setActionsEnabled(enabled);
    if (!allowed.isMissingNode()) {
      repo.setAllowedActions(allowed.stringValue());
    }
    if (shaPinning != null) {
      repo.setShaPinningRequired(shaPinning);
    }
    rows.save(repo);
  }

  /** {@code 422} with GitHub's message unless Actions is enabled for the repository. */
  static void requireEnabled(Repo repo) {
    if (!repo.isActionsEnabled()) {
      throw ApiException.unprocessable(DISABLED);
    }
  }

  /** A boolean property: {@code null} if absent. */
  private static Boolean bool(JsonNode body, String field) {
    JsonNode node = body.path(field);
    if (node.isMissingNode()) {
      return null;
    }
    if (!node.isBoolean()) {
      throw ApiException.validationFailed(FieldError.invalid(RESOURCE, field));
    }
    return node.booleanValue();
  }
}
