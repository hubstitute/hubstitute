package eu.vnagy.hubstitute.server.actions;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertGitHubError;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GHRepositoryVariable;
import tools.jackson.databind.JsonNode;

/** Actions variables (DESIGN.md §8): plain-text configuration for workflows. */
class VariablesTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token owner;
  private String login;
  private String repo;
  private String org;
  private long orgRepoId;

  @BeforeEach
  void repositories() {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    login = bootstrap.login(owner);
    assertThat(api().post("/user/repos", json("name", "example-repo"), bearer(owner)).status())
        .isEqualTo(201);
    repo = "/repos/" + login + "/example-repo";
    org = bootstrap.organization("octo-org", login);
    Api.Response created =
        api().post("/orgs/" + org + "/repos", json("name", "example-repo"), bearer(owner));
    assertThat(created.status()).isEqualTo(201);
    orgRepoId = created.json().get("id").asLong();
    assertThat(
            api()
                .post("/orgs/" + org + "/repos", json("name", "other-repo"), bearer(owner))
                .status())
        .isEqualTo(201);
  }

  @Test
  void aClientCreatesReadsChangesAndDeletesAVariable() throws Exception {
    GHRepository repository =
        github(bootstrap.tokenFor(login, "repo")).getRepository(login + "/example-repo");

    repository.createVariable("environment", "staging");

    GHRepositoryVariable variable = repository.getVariable("ENVIRONMENT");
    assertThat(variable.getName()).isEqualTo("ENVIRONMENT");
    assertThat(variable.getValue()).isEqualTo("staging");
    variable.set().value("production");
    assertThat(repository.getVariable("environment").getValue()).isEqualTo("production");
    repository.getVariable("ENVIRONMENT").delete();
    assertThat(api().get(repo + "/actions/variables/ENVIRONMENT", owner).status()).isEqualTo(404);
  }

  @Test
  void variablesAreListedRenamedAndUnique() {
    String variables = repo + "/actions/variables";
    assertThat(create(variables, "B_VAR", "b").status()).isEqualTo(201);
    assertThat(create(variables, "A_VAR", "a").status()).isEqualTo(201);

    assertGitHubError(
        create(variables, "a_var", "again"), 409, "Already exists - Variable already exists");
    Api.Response list = api().get(variables, owner);
    assertThat(list.status()).isEqualTo(200);
    assertThat(list.json().get("total_count").asInt()).isEqualTo(2);
    JsonNode first = list.json().get("variables").get(0);
    assertThat(first.get("name").asString()).isEqualTo("A_VAR");
    assertThat(first.get("value").asString()).isEqualTo("a");

    Api.Response renamed = api().patch(variables + "/A_VAR", json("name", "c_var"), bearer(owner));
    assertThat(renamed.status()).as(renamed.body()).isEqualTo(204);
    assertThat(api().get(variables + "/C_VAR", owner).json().get("value").asString())
        .isEqualTo("a");
    assertThat(api().patch(variables + "/C_VAR", json("name", "B_VAR"), bearer(owner)).status())
        .isEqualTo(409);
    assertThat(api().patch(variables + "/NOPE", json("value", "x"), bearer(owner)).status())
        .isEqualTo(404);
    assertValidationFailed(
        api().post(variables, json("name", "NO_VALUE"), bearer(owner)),
        "Variable",
        "value",
        "missing_field");
    assertValidationFailed(
        api().post(variables, json("value", "no name"), bearer(owner)),
        "Variable",
        "name",
        "missing_field");
    assertThat(create(variables, "GITHUB_SHA", "x").status()).isEqualTo(422);
    assertThat(api().delete(variables + "/C_VAR", bearer(owner)).status()).isEqualTo(204);
    assertThat(names(api().get(variables, owner).json().get("variables"))).containsExactly("B_VAR");
  }

  @Test
  void organizationVariablesHaveAVisibility() {
    String variables = "/orgs/" + org + "/actions/variables";
    Api.Response created =
        api()
            .post(
                variables,
                json(
                    "name",
                    "REGION",
                    "value",
                    "eu",
                    "visibility",
                    "selected",
                    "selected_repository_ids",
                    List.of(orgRepoId)),
                bearer(owner));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    assertThat(
            api()
                .post(
                    variables,
                    json("name", "COLOUR", "value", "blue", "visibility", "all"),
                    bearer(owner))
                .status())
        .isEqualTo(201);

    JsonNode region = api().get(variables + "/REGION", owner).json();
    assertThat(region.get("value").asString()).isEqualTo("eu");
    assertThat(region.get("visibility").asString()).isEqualTo("selected");
    assertThat(names(api().get(variables, owner).json().get("variables")))
        .containsExactly("COLOUR", "REGION");
    assertThat(orgVariablesOf("example-repo")).containsExactly("COLOUR", "REGION");
    assertThat(orgVariablesOf("other-repo")).containsExactly("COLOUR");
    assertThat(selected(variables + "/REGION")).containsExactly(orgRepoId);

    assertThat(
            api().delete(variables + "/REGION/repositories/" + orgRepoId, bearer(owner)).status())
        .isEqualTo(204);
    assertThat(selected(variables + "/REGION")).isEmpty();
    assertThat(
            api().put(variables + "/REGION/repositories/" + orgRepoId, "", bearer(owner)).status())
        .isEqualTo(204);
    assertThat(
            api()
                .put(
                    variables + "/REGION/repositories",
                    json("selected_repository_ids", List.of()),
                    bearer(owner))
                .status())
        .isEqualTo(204);
    assertThat(selected(variables + "/REGION")).isEmpty();

    // Changing the visibility away from selected forgets the repositories.
    assertThat(
            api()
                .patch(
                    variables + "/REGION", json("value", "us", "visibility", "all"), bearer(owner))
                .status())
        .isEqualTo(204);
    Api.Response changed = api().get(variables + "/REGION", owner);
    assertThat(changed.json().get("value").asString()).isEqualTo("us");
    assertThat(changed.json().get("visibility").asString()).isEqualTo("all");
    assertThat(api().get(variables + "/REGION/repositories", owner).status()).isEqualTo(409);
    assertThat(
            api()
                .put(
                    variables + "/REGION/repositories",
                    json("selected_repository_ids", List.of()),
                    bearer(owner))
                .status())
        .isEqualTo(409);
    assertThat(
            api().delete(variables + "/REGION/repositories/" + orgRepoId, bearer(owner)).status())
        .isEqualTo(409);
    assertThat(api().delete(variables + "/REGION", bearer(owner)).status()).isEqualTo(204);
    assertThat(orgVariablesOf("example-repo")).containsExactly("COLOUR");
  }

  @Test
  void membersReadNothingAndStrangersLessThanNothing() {
    Token member = bootstrap.loggedInUser("member");
    bootstrap.addMember(org, bootstrap.login(member), "member");

    assertGitHubError(
        api().get("/orgs/" + org + "/actions/variables", member),
        403,
        "Must be an organization owner.");
    assertGitHubError(
        api().post(repo + "/actions/variables", json("name", "X", "value", "y"), bearer(member)),
        403,
        "Must have admin rights to Repository.");
    // A member has write access to the organisation's repositories, not admin rights.
    assertGitHubError(
        api().get("/repos/" + org + "/example-repo/actions/variables", member),
        403,
        "Must have admin rights to Repository.");
  }

  @Test
  void malformedRequestsAreRefused() {
    String variables = "/orgs/" + org + "/actions/variables";
    assertThat(api().post(variables, "not json", bearer(owner)).status()).isEqualTo(400);
    assertValidationFailed(
        api().post(variables, json("name", 1, "value", "x", "visibility", "all"), bearer(owner)),
        "Variable",
        "name",
        "invalid");
    assertValidationFailed(
        api().post(variables, json("name", "X", "value", "x", "visibility", "some"), bearer(owner)),
        "Variable",
        "visibility",
        "invalid");
    assertValidationFailed(
        api().post(variables, json("name", "X", "value", "x"), bearer(owner)),
        "Variable",
        "visibility",
        "missing_field");
    // GitHub's limit: 48 KB.
    assertThat(
            api()
                .post(
                    repo + "/actions/variables",
                    json("name", "BIG", "value", "x".repeat(48 * 1024 + 1)),
                    bearer(owner))
                .status())
        .isEqualTo(422);
    assertThat(
            api()
                .post(
                    variables,
                    json(
                        "name",
                        "PICKED",
                        "value",
                        "x",
                        "visibility",
                        "selected",
                        "selected_repository_ids",
                        List.of(orgRepoId)),
                    bearer(owner))
                .status())
        .isEqualTo(201);
    String picked = variables + "/PICKED";
    for (Object ids : List.of("all", List.of("one"))) {
      assertValidationFailed(
          api().patch(picked, json("selected_repository_ids", ids), bearer(owner)),
          "Variable",
          "selected_repository_ids",
          "invalid");
    }
    assertValidationFailed(
        api().put(picked + "/repositories/999999999", "", bearer(owner)),
        "Variable",
        "repository_id",
        "invalid");
    assertThat(api().put(picked + "/repositories/not-a-number", "", bearer(owner)).status())
        .isEqualTo(404);
    assertThat(
            api()
                .patch(
                    picked, json("selected_repository_ids", List.of(), "value", "y"), bearer(owner))
                .status())
        .isEqualTo(204);
    assertThat(selected(picked)).isEmpty();
    assertThat(
            api().patch(picked, json("value", "x".repeat(48 * 1024 + 1)), bearer(owner)).status())
        .isEqualTo(422);
  }

  private Api.Response create(String variables, String name, String value) {
    return api().post(variables, json("name", name, "value", value), bearer(owner));
  }

  private List<Long> selected(String variable) {
    Api.Response response = api().get(variable + "/repositories", owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    List<Long> ids = new ArrayList<>();
    response.json().get("repositories").forEach(r -> ids.add(r.get("id").asLong()));
    return ids;
  }

  private List<String> orgVariablesOf(String name) {
    Api.Response response =
        api().get("/repos/" + org + "/" + name + "/actions/organization-variables", owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return names(response.json().get("variables"));
  }

  private static List<String> names(JsonNode items) {
    List<String> names = new ArrayList<>();
    items.forEach(item -> names.add(item.get("name").asString()));
    return names;
  }
}
