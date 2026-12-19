package eu.vnagy.hubstitute.server.actions;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Workflow discovery: the {@code .github/workflows} files on the default branch (DESIGN.md §8). */
class WorkflowsTest extends ActionsTestSupport {

  private static final String CI =
      """
      name: CI
      on: workflow_dispatch
      jobs:
        build:
          runs-on: ubuntu-latest
          steps:
            - run: echo hello
      """;

  @Test
  void listsTheDefaultBranchsWorkflowFilesByIdWithTheirNames() throws Exception {
    commit("main", ".github/workflows/ci.yml", CI);
    commit("main", ".github/workflows/release.yaml", "on: push\njobs: {}\n");
    // Not workflows: not YAML, or not directly in the directory.
    commit("main", ".github/workflows/README.md", "# Workflows\n");
    commit("main", ".github/workflows/nested/deep.yml", CI);
    // Not valid YAML: still a workflow, named after its path, as GitHub does.
    commit("main", ".github/workflows/broken.yml", "name: [unclosed\n");

    Api.Response response = api().get(actions + "/workflows", owner);

    assertThat(response.status()).as(response.body()).isEqualTo(200);
    JsonNode body = response.json();
    assertThat(body.get("total_count").asInt()).isEqualTo(3);
    List<String> names = new ArrayList<>();
    List<Long> ids = new ArrayList<>();
    for (JsonNode workflow : body.get("workflows")) {
      names.add(workflow.get("name").asString() + " " + workflow.get("path").asString());
      ids.add(workflow.get("id").asLong());
      assertThat(workflow.get("state").asString()).isEqualTo("active");
    }
    assertThat(ids).isSorted();
    assertThat(names)
        .containsExactlyInAnyOrder(
            "CI .github/workflows/ci.yml",
            ".github/workflows/release.yaml .github/workflows/release.yaml",
            ".github/workflows/broken.yml .github/workflows/broken.yml");

    JsonNode ci = workflow(body, ".github/workflows/ci.yml");
    long id = ci.get("id").asLong();
    assertThat(ci.get("url").asString())
        .isEqualTo("http://localhost:" + port() + actions + "/workflows/" + id);
    assertThat(ci.get("html_url").asString())
        .isEqualTo(
            "http://localhost:"
                + port()
                + "/"
                + login
                + "/example-repo/blob/main/.github/workflows/ci.yml");
    assertThat(ci.get("badge_url").asString())
        .endsWith("/" + login + "/example-repo/workflows/ci.yml/badge.svg");
    assertThat(ci.has("deleted_at")).isFalse();
  }

  @Test
  void aWorkflowIsFoundByIdAndByFileName() throws Exception {
    commit("main", ".github/workflows/ci.yml", CI);
    long id =
        api().get(actions + "/workflows", owner).json().get("workflows").get(0).get("id").asLong();

    Api.Response byId = api().get(actions + "/workflows/" + id, owner);
    Api.Response byName = api().get(actions + "/workflows/ci.yml", owner);

    assertThat(byId.status()).as(byId.body()).isEqualTo(200);
    assertThat(byName.status()).as(byName.body()).isEqualTo(200);
    assertThat(byName.json().get("id").asLong()).isEqualTo(id);
    assertThat(byId.json().get("name").asString()).isEqualTo("CI");
    assertThat(api().get(actions + "/workflows/other.yml", owner).status()).isEqualTo(404);
    assertThat(api().get(actions + "/workflows/" + (id + 1000), owner).status()).isEqualTo(404);
  }

  @Test
  void aWorkflowWhoseFileIsGoneIsDeletedAndKeepsItsIdWhenItComesBack() throws Exception {
    commit("main", ".github/workflows/ci.yml", CI);
    long id = api().get(actions + "/workflows/ci.yml", owner).json().get("id").asLong();

    local.commitChanges(
        "Remove CI", directory -> Files.delete(directory.resolve(".github/workflows/ci.yml")));
    push("main");
    JsonNode deleted = api().get(actions + "/workflows/ci.yml", owner).json();

    assertThat(deleted.get("id").asLong()).isEqualTo(id);
    assertThat(deleted.get("state").asString()).isEqualTo("deleted");
    assertThat(deleted.get("deleted_at").isNull()).isFalse();
    // Without its file, only its path is known.
    assertThat(deleted.get("name").asString()).isEqualTo(".github/workflows/ci.yml");

    commit("main", ".github/workflows/ci.yml", CI);
    JsonNode back = api().get(actions + "/workflows/ci.yml", owner).json();
    assertThat(back.get("id").asLong()).isEqualTo(id);
    assertThat(back.get("state").asString()).isEqualTo("active");
  }

  @Test
  void onlyTheDefaultBranchCounts() throws Exception {
    commit("main", "README.md", "# Example\n");
    local.checkoutNewBranch("feature");
    commit("feature", ".github/workflows/ci.yml", CI);

    Api.Response response = api().get(actions + "/workflows", owner);

    assertThat(response.json().get("total_count").asInt()).isZero();
    assertThat(api().get(actions + "/workflows/ci.yml", owner).status()).isEqualTo(404);
  }

  @Test
  void aRepositoryWithoutCommitsHasNoWorkflows() {
    Api.Response response = api().get(actions + "/workflows", owner);

    assertThat(response.status()).as(response.body()).isEqualTo(200);
    assertThat(response.json().get("total_count").asInt()).isZero();
    assertThat(response.json().get("workflows")).isEmpty();
  }

  @Test
  void workflowsArePaginated() throws Exception {
    for (String name : List.of("a", "b", "c")) {
      commit("main", ".github/workflows/" + name + ".yml", CI);
    }

    Api.Response response = api().get(actions + "/workflows?per_page=2&page=2", owner);

    assertThat(response.json().get("total_count").asInt()).isEqualTo(3);
    assertThat(response.json().get("workflows")).hasSize(1);
    assertThat(response.header("Link")).contains("rel=\"first\"");
  }

  @Test
  void aPrivateRepositorysWorkflowsAreHiddenFromOthers() throws Exception {
    commit("main", ".github/workflows/ci.yml", CI);
    assertThat(api().patch(repo, json("private", true), bearer(owner)).status()).isEqualTo(200);
    Token stranger = bootstrap.loggedInUser("stranger");

    assertThat(api().get(actions + "/workflows", stranger).status()).isEqualTo(404);
    assertThat(api().get(actions + "/workflows/ci.yml", stranger).status()).isEqualTo(404);
    assertThat(api().get(actions + "/workflows").status()).isEqualTo(404);
  }

  private int port() {
    return Integer.parseInt(baseUrl().substring(baseUrl().lastIndexOf(':') + 1));
  }

  private static JsonNode workflow(JsonNode list, String path) {
    for (JsonNode workflow : list.get("workflows")) {
      if (workflow.get("path").asString().equals(path)) {
        return workflow;
      }
    }
    throw new AssertionError(path + " not in " + list);
  }
}
