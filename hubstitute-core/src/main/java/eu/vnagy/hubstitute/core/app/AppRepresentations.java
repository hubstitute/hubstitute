package eu.vnagy.hubstitute.core.app;

import static eu.vnagy.hubstitute.core.account.UserRepresentations.timestamp;

import eu.vnagy.hubstitute.core.account.UserRepresentations;
import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.api.NodeIds;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.github.model.AppPermissions;
import eu.vnagy.hubstitute.core.github.model.InstallationAccount;
import eu.vnagy.hubstitute.core.github.model.Integration;
import eu.vnagy.hubstitute.core.github.model.IntegrationPermissions;
import eu.vnagy.hubstitute.core.github.model.Repository;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.RepoPermission;
import eu.vnagy.hubstitute.core.repo.RepoRepresentations;
import eu.vnagy.hubstitute.core.repo.Repos;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Apps and installations as GitHub's {@code integration} and {@code installation}. */
@Component
class AppRepresentations {

  private final Apps apps;
  private final UserRepresentations users;
  private final RepoRepresentations repos;
  private final GitStorage storage;
  private final ApiUrls urls;
  private final JsonMapper json;

  AppRepresentations(
      Apps apps,
      UserRepresentations users,
      RepoRepresentations repos,
      GitStorage storage,
      ApiUrls urls,
      JsonMapper json) {
    this.apps = apps;
    this.users = users;
    this.repos = repos;
    this.storage = storage;
    this.urls = urls;
    this.json = json;
  }

  Integration app(App app) {
    return new Integration(
        app.getId().intValue(),
        app.getSlug(),
        NodeIds.of("Integration", app.getId()),
        app.getClientId(),
        users.nonNullSimpleUser(app.getOwner()),
        app.getName(),
        app.getDescription(),
        urls.htmlUri("/apps/" + app.getSlug()),
        urls.htmlUri("/apps/" + app.getSlug()),
        timestamp(app.getCreatedAt()),
        timestamp(app.getUpdatedAt()),
        json.convertValue(apps.appPermissions(app), IntegrationPermissions.class),
        List.of(),
        apps.installationCount(app));
  }

  /**
   * An installation, as JSON: its {@code account} is a user (GitHub's {@code simple-user}), and the
   * generated union type would add the {@code enterprise} alternative's fields as {@code null}s.
   */
  ObjectNode installationJson(Installation installation) {
    ObjectNode node = json.valueToTree(installation(installation));
    ObjectNode account = (ObjectNode) node.get("account");
    for (String enterpriseOnly :
        List.of("description", "website_url", "created_at", "updated_at", "slug")) {
      if (account.path(enterpriseOnly).isNull()) {
        account.remove(enterpriseOnly);
      }
    }
    return node;
  }

  eu.vnagy.hubstitute.core.github.model.Installation installation(Installation installation) {
    App app = installation.getApp();
    var account = installation.getAccount();
    return new eu.vnagy.hubstitute.core.github.model.Installation(
        installation.getId().intValue(),
        json.convertValue(users.nonNullSimpleUser(account), InstallationAccount.class),
        installation.isAllRepositories()
            ? eu.vnagy.hubstitute.core.github.model.Installation.RepositorySelectionEnum.ALL
            : eu.vnagy.hubstitute.core.github.model.Installation.RepositorySelectionEnum.SELECTED,
        urls.apiUri("/app/installations/" + installation.getId() + "/access_tokens"),
        urls.apiUri("/installation/repositories"),
        urls.htmlUri(
            (account.isOrganization() ? "/organizations/" + account.getLogin() : "")
                + "/settings/installations/"
                + installation.getId()),
        app.getId().intValue(),
        app.getClientId(),
        account.getId().intValue(),
        account.getType().gitHubName(),
        permissions(apps.installationPermissions(installation)),
        List.of(),
        timestamp(installation.getCreatedAt()),
        timestamp(installation.getUpdatedAt()),
        null,
        null,
        List.of(),
        app.getSlug(),
        null,
        null,
        null);
  }

  AppPermissions permissions(java.util.Map<String, String> permissions) {
    return json.convertValue(permissions, AppPermissions.class);
  }

  /** A repository, as an installation sees it. */
  Repository repository(Repo repo, RepoPermission permission) {
    return repos.repository(
        new Repos.Visible(repo, permission), storage.defaultBranch(repo.getId()), true);
  }
}
