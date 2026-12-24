package eu.vnagy.hubstitute.server.actions;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubErrorWithoutStatus;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Sodium;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GHRepositoryPublicKey;
import tools.jackson.databind.JsonNode;

/**
 * Actions secrets: encrypted by the client for the repository's or organisation's public key, never
 * returned.
 */
class SecretsTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token owner;
  private String login;
  private String repo;
  private String org;
  private long orgRepoId;
  private long otherOrgRepoId;

  @BeforeEach
  void repositories() {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    login = bootstrap.login(owner);
    assertThat(api().post("/user/repos", json("name", "example-repo"), bearer(owner)).status())
        .isEqualTo(201);
    repo = "/repos/" + login + "/example-repo";
    org = bootstrap.organization("octo-org", login);
    orgRepoId = orgRepo("example-repo");
    otherOrgRepoId = orgRepo("other-repo");
  }

  @Test
  void aClientEncryptsASecretForTheRepositorysKeyAndOnlySeesItsName() throws Exception {
    GHRepository repository =
        github(bootstrap.tokenFor(login, "repo")).getRepository(login + "/example-repo");
    GHRepositoryPublicKey key = repository.getPublicKey();
    assertThat(key.getKeyId()).isNotBlank();
    // The key is kept: clients may cache it.
    assertThat(repository.getPublicKey().getKey()).isEqualTo(key.getKey());

    repository.createSecret("api_key", Sodium.seal(key.getKey(), "s3cr3t"), key.getKeyId());

    Api.Response secret = api().get(repo + "/actions/secrets/API_KEY", owner);
    assertThat(secret.status()).as(secret.body()).isEqualTo(200);
    assertThat(secret.json().get("name").asString()).isEqualTo("API_KEY");
    assertThat(secret.json().has("value")).isFalse();
    assertThat(secret.body()).doesNotContain("s3cr3t");
    assertThat(secret.json().get("created_at").asString()).isNotBlank();
    // Names are case-insensitive.
    assertThat(api().get(repo + "/actions/secrets/api_key", owner).status()).isEqualTo(200);
  }

  @Test
  void creatingIs201AndUpdating204() {
    JsonNode key = api().get(repo + "/actions/secrets/public-key", owner).json();

    Api.Response created = put(repo + "/actions/secrets/TOKEN", key, "one");
    Api.Response updated = put(repo + "/actions/secrets/token", key, "two");

    assertThat(created.status()).as(created.body()).isEqualTo(201);
    assertThat(created.json().isEmpty()).isTrue();
    assertThat(updated.status()).as(updated.body()).isEqualTo(204);
    put(repo + "/actions/secrets/OTHER", key, "three");
    Api.Response list = api().get(repo + "/actions/secrets?per_page=1", owner);
    assertThat(list.status()).isEqualTo(200);
    assertThat(list.json().get("total_count").asInt()).isEqualTo(2);
    assertThat(names(list.json().get("secrets"))).containsExactly("OTHER");
    assertThat(list.header("Link")).contains("rel=\"next\"");

    assertThat(api().delete(repo + "/actions/secrets/TOKEN", bearer(owner)).status())
        .isEqualTo(204);
    assertThat(api().get(repo + "/actions/secrets/TOKEN", owner).status()).isEqualTo(404);
    assertThat(api().delete(repo + "/actions/secrets/TOKEN", bearer(owner)).status())
        .isEqualTo(404);
  }

  @Test
  void whatCantBeDecryptedOrIsBadlyNamedIsRefused() {
    JsonNode key = api().get(repo + "/actions/secrets/public-key", owner).json();
    String keyId = key.get("key_id").asString();

    Api.Response garbage =
        api()
            .put(
                repo + "/actions/secrets/TOKEN",
                json("encrypted_value", "bm90IGEgc2VhbGVkIGJveA==", "key_id", keyId),
                bearer(owner));
    Api.Response otherKey =
        api()
            .put(
                repo + "/actions/secrets/TOKEN",
                json("encrypted_value", Sodium.seal(key.get("key").asString(), "x"), "key_id", "1"),
                bearer(owner));
    String orgKey =
        api()
            .get("/orgs/" + org + "/actions/secrets/public-key", owner)
            .json()
            .get("key")
            .asString();
    Api.Response forAnotherKey =
        api()
            .put(
                repo + "/actions/secrets/TOKEN",
                json("encrypted_value", Sodium.seal(orgKey, "x"), "key_id", keyId),
                bearer(owner));
    Api.Response lowOrder =
        api()
            .put(
                repo + "/actions/secrets/TOKEN",
                json(
                    "encrypted_value",
                    java.util.Base64.getEncoder().encodeToString(new byte[64]),
                    "key_id",
                    keyId),
                bearer(owner));
    Api.Response missing =
        api().put(repo + "/actions/secrets/TOKEN", json("key_id", keyId), bearer(owner));

    assertGitHubErrorWithoutStatus(garbage, 422, "Bad request - could not decrypt the secret.");
    assertGitHubErrorWithoutStatus(otherKey, 422, "Bad request - could not decrypt the secret.");
    assertGitHubErrorWithoutStatus(
        forAnotherKey, 422, "Bad request - could not decrypt the secret.");
    assertGitHubErrorWithoutStatus(lowOrder, 422, "Bad request - could not decrypt the secret.");
    assertValidationFailed(missing, "Secret", "encrypted_value", "missing_field");
    for (String name : List.of("GITHUB_TOKEN", "1ST", "WITH-DASH")) {
      assertThat(put(repo + "/actions/secrets/" + name, key, "x").status()).as(name).isEqualTo(422);
    }
    assertThat(api().get(repo + "/actions/secrets", owner).json().get("total_count").asInt())
        .isZero();
  }

  @Test
  void onlyAdministratorsManageSecrets() {
    Token reader = bootstrap.loggedInUser("reader");
    JsonNode key = api().get(repo + "/actions/secrets/public-key", owner).json();
    put(repo + "/actions/secrets/TOKEN", key, "x");

    assertGitHubError(
        api().get(repo + "/actions/secrets", reader), 403, "Must have admin rights to Repository.");
    assertGitHubError(
        api().get(repo + "/actions/secrets/public-key", reader),
        403,
        "Must have admin rights to Repository.");
    assertThat(api().get(repo + "/actions/secrets").status()).isEqualTo(401);
    assertGitHubError(
        api().get("/orgs/" + org + "/actions/secrets", reader),
        403,
        "Must be an organization owner.");
    assertThat(api().get("/orgs/no-such-org/actions/secrets", owner).status()).isEqualTo(404);
  }

  @Test
  void organizationSecretsGoToTheRepositoriesTheirVisibilityNames() {
    String secrets = "/orgs/" + org + "/actions/secrets";
    JsonNode key = api().get(secrets + "/public-key", owner).json();
    assertThat(key.get("key").asString())
        .isNotEqualTo(
            api().get(repo + "/actions/secrets/public-key", owner).json().get("key").asString());

    Api.Response created =
        api()
            .put(
                secrets + "/DEPLOY_KEY",
                orgSecret(key, "k", "selected", List.of(orgRepoId)),
                bearer(owner));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    put(secrets + "/EVERYWHERE", key, "e", "all");

    Api.Response list = api().get(secrets, owner);
    assertThat(list.status()).isEqualTo(200);
    assertThat(names(list.json().get("secrets"))).containsExactly("DEPLOY_KEY", "EVERYWHERE");
    JsonNode deployKey = api().get(secrets + "/DEPLOY_KEY", owner).json();
    assertThat(deployKey.get("visibility").asString()).isEqualTo("selected");
    assertThat(deployKey.get("selected_repositories_url").asString())
        .endsWith(secrets + "/DEPLOY_KEY/repositories");
    assertThat(api().get(secrets + "/EVERYWHERE", owner).json().has("selected_repositories_url"))
        .isFalse();
    assertThat(selected(secrets + "/DEPLOY_KEY")).containsExactly(orgRepoId);
    assertThat(orgSecretsOf("example-repo")).containsExactly("DEPLOY_KEY", "EVERYWHERE");
    assertThat(orgSecretsOf("other-repo")).containsExactly("EVERYWHERE");

    assertThat(
            api()
                .put(secrets + "/DEPLOY_KEY/repositories/" + otherOrgRepoId, "", bearer(owner))
                .status())
        .isEqualTo(204);
    assertThat(selected(secrets + "/DEPLOY_KEY"))
        .containsExactlyInAnyOrder(orgRepoId, otherOrgRepoId);
    assertThat(
            api().delete(secrets + "/DEPLOY_KEY/repositories/" + orgRepoId, bearer(owner)).status())
        .isEqualTo(204);
    assertThat(selected(secrets + "/DEPLOY_KEY")).containsExactly(otherOrgRepoId);
    assertThat(
            api()
                .put(
                    secrets + "/DEPLOY_KEY/repositories",
                    json("selected_repository_ids", List.of(orgRepoId)),
                    bearer(owner))
                .status())
        .isEqualTo(204);
    assertThat(selected(secrets + "/DEPLOY_KEY")).containsExactly(orgRepoId);
    // Only a secret for selected repositories has them.
    assertThat(
            api()
                .put(secrets + "/EVERYWHERE/repositories/" + orgRepoId, "", bearer(owner))
                .status())
        .isEqualTo(409);
    // A repository of somebody else's is no repository of the organisation's.
    Api.Response foreign =
        api()
            .put(
                secrets + "/DEPLOY_KEY/repositories",
                json("selected_repository_ids", List.of(999_999_999L)),
                bearer(owner));
    assertThat(foreign.status()).isEqualTo(422);

    assertThat(api().delete(secrets + "/DEPLOY_KEY", bearer(owner)).status()).isEqualTo(204);
    assertThat(orgSecretsOf("example-repo")).containsExactly("EVERYWHERE");
  }

  @Test
  void privateVisibilityIsForPrivateRepositories() {
    String secrets = "/orgs/" + org + "/actions/secrets";
    JsonNode key = api().get(secrets + "/public-key", owner).json();
    assertThat(
            api()
                .patch("/repos/" + org + "/other-repo", json("private", true), bearer(owner))
                .status())
        .isEqualTo(200);

    put(secrets + "/PRIVATE_ONLY", key, "p", "private");

    assertThat(orgSecretsOf("example-repo")).isEmpty();
    assertThat(orgSecretsOf("other-repo")).containsExactly("PRIVATE_ONLY");
    assertThat(
            api()
                .put(
                    secrets + "/PRIVATE_ONLY",
                    orgSecret(key, "p", "nope", List.of()),
                    bearer(owner))
                .status())
        .isEqualTo(422);
    assertValidationFailed(
        api().put(secrets + "/NO_VISIBILITY", orgSecret(key, "p", null, null), bearer(owner)),
        "Secret",
        "visibility",
        "missing_field");
  }

  /**
   * A selected repository is matched by its ID's value, whatever its size: IDs above 127 are where
   * comparing boxed IDs by reference stops working.
   */
  @Test
  void aSelectedRepositoryWithALargeIdGetsTheSecret() {
    String name = "large-id";
    long large = orgRepo(name);
    for (int i = 1; large <= 127; i++) {
      name = "large-id-" + i;
      large = orgRepo(name);
    }
    String secrets = "/orgs/" + org + "/actions/secrets";
    JsonNode key = api().get(secrets + "/public-key", owner).json();

    Api.Response created =
        api()
            .put(
                secrets + "/SELECTED",
                orgSecret(key, "s", "selected", List.of(large)),
                bearer(owner));
    assertThat(created.status()).as(created.body()).isEqualTo(201);

    assertThat(selected(secrets + "/SELECTED")).containsExactly(large);
    assertThat(orgSecretsOf(name)).containsExactly("SELECTED");
    assertThat(orgSecretsOf("example-repo")).isEmpty();
  }

  private long orgRepo(String name) {
    Api.Response created = api().post("/orgs/" + org + "/repos", json("name", name), bearer(owner));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    return created.json().get("id").asLong();
  }

  private Api.Response put(String path, JsonNode key, String value) {
    return api()
        .put(
            path,
            json(
                "encrypted_value",
                Sodium.seal(key.get("key").asString(), value),
                "key_id",
                key.get("key_id").asString()),
            bearer(owner));
  }

  private void put(String path, JsonNode key, String value, String visibility) {
    Api.Response response = api().put(path, orgSecret(key, value, visibility, null), bearer(owner));
    assertThat(response.status()).as(response.body()).isEqualTo(201);
  }

  private static String orgSecret(JsonNode key, String value, String visibility, List<Long> ids) {
    Map<String, Object> body = new java.util.LinkedHashMap<>();
    body.put("encrypted_value", Sodium.seal(key.get("key").asString(), value));
    body.put("key_id", key.get("key_id").asString());
    if (visibility != null) {
      body.put("visibility", visibility);
    }
    if (ids != null) {
      body.put("selected_repository_ids", ids);
    }
    return Api.json(
        body.entrySet().stream()
            .flatMap(e -> java.util.stream.Stream.of(e.getKey(), e.getValue()))
            .toArray());
  }

  private List<Long> selected(String secret) {
    Api.Response response = api().get(secret + "/repositories", owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    List<Long> ids = new ArrayList<>();
    response.json().get("repositories").forEach(r -> ids.add(r.get("id").asLong()));
    assertThat(response.json().get("total_count").asInt()).isEqualTo(ids.size());
    return ids;
  }

  private List<String> orgSecretsOf(String name) {
    Api.Response response =
        api().get("/repos/" + org + "/" + name + "/actions/organization-secrets", owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return names(response.json().get("secrets"));
  }

  private static List<String> names(JsonNode items) {
    List<String> names = new ArrayList<>();
    items.forEach(item -> names.add(item.get("name").asString()));
    return names;
  }
}
