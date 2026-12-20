package eu.vnagy.hubstitute.core.actions.secrets;

import static eu.vnagy.hubstitute.core.account.UserRepresentations.timestamp;

import eu.vnagy.hubstitute.core.actions.secrets.ActionsValue.Kind;
import eu.vnagy.hubstitute.core.actions.secrets.ActionsValue.Visibility;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.api.Paginator;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.github.model.ActionsListOrgSecrets200Response;
import eu.vnagy.hubstitute.core.github.model.ActionsListOrgVariables200Response;
import eu.vnagy.hubstitute.core.github.model.ActionsListRepoOrganizationSecrets200Response;
import eu.vnagy.hubstitute.core.github.model.ActionsListRepoOrganizationVariables200Response;
import eu.vnagy.hubstitute.core.github.model.ActionsListSelectedReposForOrgSecret200Response;
import eu.vnagy.hubstitute.core.github.model.ActionsPublicKey;
import eu.vnagy.hubstitute.core.github.model.ActionsSecret;
import eu.vnagy.hubstitute.core.github.model.ActionsVariable;
import eu.vnagy.hubstitute.core.github.model.OrganizationActionsSecret;
import eu.vnagy.hubstitute.core.github.model.OrganizationActionsVariable;
import eu.vnagy.hubstitute.core.repo.RepoRepresentations;
import eu.vnagy.hubstitute.core.repo.Repos;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Actions secrets and variables of repositories and organisations (DESIGN.md §8). */
@RestController
public class SecretsAndVariablesController {

  private static final String REPO = "/repos/{owner}/{repo}/actions";
  private static final String ORG = "/orgs/{org}/actions";

  private final SecretsAndVariables service;
  private final Repos repos;
  private final RepoRepresentations repoRepresentations;
  private final GitStorage storage;
  private final ApiUrls urls;
  private final Paginator paginator;

  public SecretsAndVariablesController(
      SecretsAndVariables service,
      Repos repos,
      RepoRepresentations repoRepresentations,
      GitStorage storage,
      ApiUrls urls,
      Paginator paginator) {
    this.service = service;
    this.repos = repos;
    this.repoRepresentations = repoRepresentations;
    this.storage = storage;
    this.urls = urls;
    this.paginator = paginator;
  }

  // Public keys.

  /** {@code actions/get-repo-public-key} */
  @GetMapping(REPO + "/secrets/public-key")
  public ActionsPublicKey repoPublicKey(
      @PathVariable String owner,
      @PathVariable String repo,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return publicKey(service.repository(owner, repo, caller));
  }

  /** {@code actions/get-org-public-key} */
  @GetMapping(ORG + "/secrets/public-key")
  public ActionsPublicKey orgPublicKey(
      @PathVariable String org, @AuthenticationPrincipal AuthenticatedAccount caller) {
    return publicKey(service.organization(org, caller));
  }

  private ActionsPublicKey publicKey(Scope scope) {
    ActionsKeyPair pair = service.keyPair(scope);
    return new ActionsPublicKey(pair.getKeyId(), pair.getPublicKey(), null, null, null, null);
  }

  // Repository secrets.

  /** {@code actions/list-repo-secrets} */
  @GetMapping(REPO + "/secrets")
  public ResponseEntity<ActionsListRepoOrganizationSecrets200Response> listRepoSecrets(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    List<ActionsValue> all = service.list(service.repository(owner, repo, caller), Kind.SECRET);
    return page(
        all,
        perPage,
        page,
        request,
        items ->
            new ActionsListRepoOrganizationSecrets200Response(
                all.size(), items.stream().map(this::secret).toList()));
  }

  /** {@code actions/list-repo-organization-secrets} */
  @GetMapping(REPO + "/organization-secrets")
  public ResponseEntity<ActionsListRepoOrganizationSecrets200Response> listRepoOrgSecrets(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    List<ActionsValue> all =
        service.organizationValuesFor(service.repository(owner, repo, caller), Kind.SECRET);
    return page(
        all,
        perPage,
        page,
        request,
        items ->
            new ActionsListRepoOrganizationSecrets200Response(
                all.size(), items.stream().map(this::secret).toList()));
  }

  /** {@code actions/get-repo-secret} */
  @GetMapping(REPO + "/secrets/{name}")
  public ActionsSecret getRepoSecret(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String name,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return secret(service.get(service.repository(owner, repo, caller), Kind.SECRET, name));
  }

  /** {@code actions/create-or-update-repo-secret}: {@code 201} when created, {@code 204} after. */
  @PutMapping(REPO + "/secrets/{name}")
  public ResponseEntity<Map<String, Object>> putRepoSecret(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String name,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return createdOrUpdated(service.putSecret(service.repository(owner, repo, caller), name, body));
  }

  /** {@code actions/delete-repo-secret} */
  @DeleteMapping(REPO + "/secrets/{name}")
  public ResponseEntity<Void> deleteRepoSecret(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String name,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    service.delete(service.repository(owner, repo, caller), Kind.SECRET, name);
    return ResponseEntity.noContent().build();
  }

  // Organisation secrets.

  /** {@code actions/list-org-secrets} */
  @GetMapping(ORG + "/secrets")
  public ResponseEntity<ActionsListOrgSecrets200Response> listOrgSecrets(
      @PathVariable String org,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    List<ActionsValue> all = service.list(service.organization(org, caller), Kind.SECRET);
    return page(
        all,
        perPage,
        page,
        request,
        items ->
            new ActionsListOrgSecrets200Response(
                all.size(), items.stream().map(this::orgSecret).toList()));
  }

  /** {@code actions/get-org-secret} */
  @GetMapping(ORG + "/secrets/{name}")
  public OrganizationActionsSecret getOrgSecret(
      @PathVariable String org,
      @PathVariable String name,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return orgSecret(service.get(service.organization(org, caller), Kind.SECRET, name));
  }

  /** {@code actions/create-or-update-org-secret} */
  @PutMapping(ORG + "/secrets/{name}")
  public ResponseEntity<Map<String, Object>> putOrgSecret(
      @PathVariable String org,
      @PathVariable String name,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return createdOrUpdated(service.putSecret(service.organization(org, caller), name, body));
  }

  /** {@code actions/delete-org-secret} */
  @DeleteMapping(ORG + "/secrets/{name}")
  public ResponseEntity<Void> deleteOrgSecret(
      @PathVariable String org,
      @PathVariable String name,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    service.delete(service.organization(org, caller), Kind.SECRET, name);
    return ResponseEntity.noContent().build();
  }

  /** {@code actions/list-selected-repos-for-org-secret} */
  @GetMapping(ORG + "/secrets/{name}/repositories")
  public ResponseEntity<ActionsListSelectedReposForOrgSecret200Response> listSecretRepositories(
      @PathVariable String org,
      @PathVariable String name,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    return withoutConflictBody(
        () -> selected(org, Kind.SECRET, name, perPage, page, caller, request));
  }

  /** {@code actions/set-selected-repos-for-org-secret} */
  @PutMapping(ORG + "/secrets/{name}/repositories")
  public ResponseEntity<Void> setSecretRepositories(
      @PathVariable String org,
      @PathVariable String name,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return withoutConflictBody(() -> {
      service.setSelected(service.organization(org, caller), Kind.SECRET, name, body);
      return ResponseEntity.noContent().build();
    });
  }

  /** {@code actions/add-selected-repo-to-org-secret} */
  @PutMapping(ORG + "/secrets/{name}/repositories/{repositoryId}")
  public ResponseEntity<Void> addSecretRepository(
      @PathVariable String org,
      @PathVariable String name,
      @PathVariable String repositoryId,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return withoutConflictBody(() -> {
      service.addSelected(
          service.organization(org, caller), Kind.SECRET, name, repositoryId(repositoryId));
      return ResponseEntity.noContent().build();
    });
  }

  /** {@code actions/remove-selected-repo-from-org-secret} */
  @DeleteMapping(ORG + "/secrets/{name}/repositories/{repositoryId}")
  public ResponseEntity<Void> removeSecretRepository(
      @PathVariable String org,
      @PathVariable String name,
      @PathVariable String repositoryId,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return withoutConflictBody(() -> {
      service.removeSelected(
          service.organization(org, caller), Kind.SECRET, name, repositoryId(repositoryId));
      return ResponseEntity.noContent().build();
    });
  }

  // Repository variables.

  /** {@code actions/list-repo-variables} */
  @GetMapping(REPO + "/variables")
  public ResponseEntity<ActionsListRepoOrganizationVariables200Response> listRepoVariables(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    List<ActionsValue> all = service.list(service.repository(owner, repo, caller), Kind.VARIABLE);
    return page(
        all,
        perPage,
        page,
        request,
        items ->
            new ActionsListRepoOrganizationVariables200Response(
                all.size(), items.stream().map(this::variable).toList()));
  }

  /** {@code actions/list-repo-organization-variables} */
  @GetMapping(REPO + "/organization-variables")
  public ResponseEntity<ActionsListRepoOrganizationVariables200Response> listRepoOrgVariables(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    List<ActionsValue> all =
        service.organizationValuesFor(service.repository(owner, repo, caller), Kind.VARIABLE);
    return page(
        all,
        perPage,
        page,
        request,
        items ->
            new ActionsListRepoOrganizationVariables200Response(
                all.size(), items.stream().map(this::variable).toList()));
  }

  /** {@code actions/create-repo-variable} */
  @PostMapping(REPO + "/variables")
  public ResponseEntity<Map<String, Object>> createRepoVariable(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    service.createVariable(service.repository(owner, repo, caller), body);
    return createdOrUpdated(true);
  }

  /** {@code actions/get-repo-variable} */
  @GetMapping(REPO + "/variables/{name}")
  public ActionsVariable getRepoVariable(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String name,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return variable(service.get(service.repository(owner, repo, caller), Kind.VARIABLE, name));
  }

  /** {@code actions/update-repo-variable} */
  @PatchMapping(REPO + "/variables/{name}")
  public ResponseEntity<Void> updateRepoVariable(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String name,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    service.updateVariable(service.repository(owner, repo, caller), name, body);
    return ResponseEntity.noContent().build();
  }

  /** {@code actions/delete-repo-variable} */
  @DeleteMapping(REPO + "/variables/{name}")
  public ResponseEntity<Void> deleteRepoVariable(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String name,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    service.delete(service.repository(owner, repo, caller), Kind.VARIABLE, name);
    return ResponseEntity.noContent().build();
  }

  // Organisation variables.

  /** {@code actions/list-org-variables} */
  @GetMapping(ORG + "/variables")
  public ResponseEntity<ActionsListOrgVariables200Response> listOrgVariables(
      @PathVariable String org,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    List<ActionsValue> all = service.list(service.organization(org, caller), Kind.VARIABLE);
    return page(
        all,
        perPage,
        page,
        request,
        items ->
            new ActionsListOrgVariables200Response(
                all.size(), items.stream().map(this::orgVariable).toList()));
  }

  /** {@code actions/create-org-variable} */
  @PostMapping(ORG + "/variables")
  public ResponseEntity<Map<String, Object>> createOrgVariable(
      @PathVariable String org,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    service.createVariable(service.organization(org, caller), body);
    return createdOrUpdated(true);
  }

  /** {@code actions/get-org-variable} */
  @GetMapping(ORG + "/variables/{name}")
  public OrganizationActionsVariable getOrgVariable(
      @PathVariable String org,
      @PathVariable String name,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return orgVariable(service.get(service.organization(org, caller), Kind.VARIABLE, name));
  }

  /** {@code actions/update-org-variable} */
  @PatchMapping(ORG + "/variables/{name}")
  public ResponseEntity<Void> updateOrgVariable(
      @PathVariable String org,
      @PathVariable String name,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    service.updateVariable(service.organization(org, caller), name, body);
    return ResponseEntity.noContent().build();
  }

  /** {@code actions/delete-org-variable} */
  @DeleteMapping(ORG + "/variables/{name}")
  public ResponseEntity<Void> deleteOrgVariable(
      @PathVariable String org,
      @PathVariable String name,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    service.delete(service.organization(org, caller), Kind.VARIABLE, name);
    return ResponseEntity.noContent().build();
  }

  /** {@code actions/list-selected-repos-for-org-variable} */
  @GetMapping(ORG + "/variables/{name}/repositories")
  public ResponseEntity<ActionsListSelectedReposForOrgSecret200Response> listVariableRepositories(
      @PathVariable String org,
      @PathVariable String name,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    return withoutConflictBody(
        () -> selected(org, Kind.VARIABLE, name, perPage, page, caller, request));
  }

  /** {@code actions/set-selected-repos-for-org-variable} */
  @PutMapping(ORG + "/variables/{name}/repositories")
  public ResponseEntity<Void> setVariableRepositories(
      @PathVariable String org,
      @PathVariable String name,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return withoutConflictBody(() -> {
      service.setSelected(service.organization(org, caller), Kind.VARIABLE, name, body);
      return ResponseEntity.noContent().build();
    });
  }

  /** {@code actions/add-selected-repo-to-org-variable} */
  @PutMapping(ORG + "/variables/{name}/repositories/{repositoryId}")
  public ResponseEntity<Void> addVariableRepository(
      @PathVariable String org,
      @PathVariable String name,
      @PathVariable String repositoryId,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return withoutConflictBody(() -> {
      service.addSelected(
          service.organization(org, caller), Kind.VARIABLE, name, repositoryId(repositoryId));
      return ResponseEntity.noContent().build();
    });
  }

  /** {@code actions/remove-selected-repo-from-org-variable} */
  @DeleteMapping(ORG + "/variables/{name}/repositories/{repositoryId}")
  public ResponseEntity<Void> removeVariableRepository(
      @PathVariable String org,
      @PathVariable String name,
      @PathVariable String repositoryId,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return withoutConflictBody(() -> {
      service.removeSelected(
          service.organization(org, caller), Kind.VARIABLE, name, repositoryId(repositoryId));
      return ResponseEntity.noContent().build();
    });
  }

  // Representations.

  private ActionsSecret secret(ActionsValue value) {
    return new ActionsSecret(
        value.getName(), timestamp(value.getCreatedAt()), timestamp(value.getUpdatedAt()));
  }

  private OrganizationActionsSecret orgSecret(ActionsValue value) {
    return new OrganizationActionsSecret(
        value.getName(),
        timestamp(value.getCreatedAt()),
        timestamp(value.getUpdatedAt()),
        OrganizationActionsSecret.VisibilityEnum.fromValue(visibility(value)),
        selectedUrl(value, "secrets"));
  }

  private ActionsVariable variable(ActionsValue value) {
    return new ActionsVariable(
        value.getName(),
        value.getValue(),
        timestamp(value.getCreatedAt()),
        timestamp(value.getUpdatedAt()));
  }

  private OrganizationActionsVariable orgVariable(ActionsValue value) {
    return new OrganizationActionsVariable(
        value.getName(),
        value.getValue(),
        timestamp(value.getCreatedAt()),
        timestamp(value.getUpdatedAt()),
        OrganizationActionsVariable.VisibilityEnum.fromValue(visibility(value)),
        selectedUrl(value, "variables"));
  }

  private static String visibility(ActionsValue value) {
    return value.getVisibility().name().toLowerCase(java.util.Locale.ROOT);
  }

  /** Only for {@code selected}, as GitHub has it. */
  private java.net.URI selectedUrl(ActionsValue value, String kind) {
    return value.getVisibility() == Visibility.SELECTED
        ? urls.apiUri(
            "/orgs/"
                + value.getOrganization().getLogin()
                + "/actions/"
                + kind
                + "/"
                + value.getName()
                + "/repositories")
        : null;
  }

  private ResponseEntity<ActionsListSelectedReposForOrgSecret200Response> selected(
      String org,
      Kind kind,
      String name,
      String perPage,
      String page,
      AuthenticatedAccount caller,
      HttpServletRequest request) {
    var all = service.selected(service.organization(org, caller), kind, name);
    return page(
        all,
        perPage,
        page,
        request,
        items ->
            new ActionsListSelectedReposForOrgSecret200Response(
                all.size(),
                items.stream()
                    .map(repo ->
                        repoRepresentations.minimal(
                            new Repos.Visible(repo, repos.permission(repo, caller)),
                            storage.defaultBranch(repo.getId()),
                            true))
                    .toList()));
  }

  private <T, B> ResponseEntity<B> page(
      List<T> all,
      String perPage,
      String page,
      HttpServletRequest request,
      Function<List<T>, B> body) {
    Paginator.Page<T> slice = paginator.slice(all, perPage, page, request);
    ResponseEntity.BodyBuilder response = ResponseEntity.ok();
    slice.link().ifPresent(link -> response.header("Link", link));
    return response.body(body.apply(slice.items()));
  }

  /**
   * A {@code 409} (the visibility isn't {@code selected}) without a body, as the description has it
   * for the selected-repository endpoints.
   */
  private static <T> ResponseEntity<T> withoutConflictBody(
      java.util.function.Supplier<ResponseEntity<T>> call) {
    try {
      return call.get();
    } catch (ApiException e) {
      if (e.status() == HttpStatus.CONFLICT) {
        return ResponseEntity.status(HttpStatus.CONFLICT).build();
      }
      throw e;
    }
  }

  /** {@code 201} with GitHub's empty object, or {@code 204}. */
  private static ResponseEntity<Map<String, Object>> createdOrUpdated(boolean created) {
    return created
        ? ResponseEntity.status(HttpStatus.CREATED).body(Map.of())
        : ResponseEntity.noContent().build();
  }

  private static long repositoryId(String id) {
    try {
      return Long.parseLong(id);
    } catch (NumberFormatException e) {
      throw ApiException.notFound();
    }
  }
}
