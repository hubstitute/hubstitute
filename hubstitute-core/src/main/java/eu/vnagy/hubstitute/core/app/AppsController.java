package eu.vnagy.hubstitute.core.app;

import eu.vnagy.hubstitute.core.api.Paginator;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.github.model.AppsListReposAccessibleToInstallation200Response;
import eu.vnagy.hubstitute.core.github.model.AppsListReposAccessibleToInstallation200ResponseRepositoriesInner;
import eu.vnagy.hubstitute.core.github.model.InstallationToken;
import eu.vnagy.hubstitute.core.github.model.Integration;
import jakarta.servlet.http.HttpServletRequest;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** GitHub Apps' endpoints (DESIGN.md §5, "GitHub Apps"). */
@RestController
public class AppsController {

  private final Apps apps;
  private final AppRepresentations representations;
  private final Paginator paginator;
  private final JsonMapper json;

  AppsController(
      Apps apps, AppRepresentations representations, Paginator paginator, JsonMapper json) {
    this.apps = apps;
    this.representations = representations;
    this.paginator = paginator;
    this.json = json;
  }

  /** {@code apps/get-authenticated} */
  @GetMapping("/app")
  public Integration app(@AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.app(apps.app(caller));
  }

  /** {@code apps/list-installations} */
  @GetMapping("/app/installations")
  public ResponseEntity<List<ObjectNode>> installations(
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    return paginator.page(
        apps.installations(caller).stream().map(representations::installationJson).toList(),
        perPage,
        page,
        request);
  }

  /** {@code apps/get-installation} */
  @GetMapping("/app/installations/{id}")
  public ObjectNode installation(
      @PathVariable String id, @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.installationJson(apps.installation(caller, id));
  }

  /** {@code apps/get-org-installation} */
  @GetMapping("/orgs/{org}/installation")
  public ObjectNode orgInstallation(
      @PathVariable String org, @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.installationJson(apps.installationOn(caller, org));
  }

  /** {@code apps/get-user-installation}: for organisations too, as on GitHub. */
  @GetMapping("/users/{username}/installation")
  public ObjectNode userInstallation(
      @PathVariable String username, @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.installationJson(apps.installationOn(caller, username));
  }

  /** {@code apps/get-repo-installation} */
  @GetMapping("/repos/{owner}/{repo}/installation")
  public ObjectNode repoInstallation(
      @PathVariable String owner,
      @PathVariable String repo,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representations.installationJson(apps.installationFor(caller, owner, repo));
  }

  /** {@code apps/create-installation-access-token} */
  @PostMapping("/app/installations/{id}/access_tokens")
  public ResponseEntity<InstallationToken> token(
      @PathVariable String id,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Apps.Minted minted = apps.mint(caller, id, body);
    var permission = Apps.level(minted.permissions());
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            new InstallationToken(
                minted.token(),
                minted.expiresAt().atOffset(ZoneOffset.UTC).toString(),
                representations.permissions(minted.permissions()),
                minted.narrowed()
                    ? InstallationToken.RepositorySelectionEnum.SELECTED
                    : InstallationToken.RepositorySelectionEnum.ALL,
                minted.repositories().stream()
                    .map(repo -> representations.repository(repo, permission))
                    .toList(),
                null,
                null,
                null));
  }

  /** {@code apps/revoke-installation-access-token} */
  @DeleteMapping("/installation/token")
  public ResponseEntity<Void> revoke(@AuthenticationPrincipal AuthenticatedAccount caller) {
    apps.revoke(caller);
    return ResponseEntity.noContent().build();
  }

  /** {@code apps/list-repos-accessible-to-installation} */
  @GetMapping("/installation/repositories")
  public ResponseEntity<AppsListReposAccessibleToInstallation200Response> repositories(
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    Apps.Accessible accessible = apps.accessible(caller);
    var permission = caller.installation().permission();
    List<AppsListReposAccessibleToInstallation200ResponseRepositoriesInner> all =
        accessible.repositories().stream()
            .map(repo ->
                json.convertValue(
                    representations.repository(repo, permission),
                    AppsListReposAccessibleToInstallation200ResponseRepositoriesInner.class))
            .toList();
    ResponseEntity<List<AppsListReposAccessibleToInstallation200ResponseRepositoriesInner>> page1 =
        paginator.page(all, perPage, page, request);
    ResponseEntity.BodyBuilder response = ResponseEntity.ok();
    page1
        .getHeaders()
        .forEach((name, values) -> response.header(name, values.toArray(String[]::new)));
    return response.body(
        new AppsListReposAccessibleToInstallation200Response(
            all.size(),
            page1.getBody(),
            accessible.installation().isAllRepositories() ? "all" : "selected"));
  }
}
