package eu.vnagy.hubstitute.server.actions;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.LocalGit.token;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import eu.vnagy.hubstitute.server.testsupport.Token;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import tools.jackson.databind.JsonNode;

/**
 * A public repository, {@code example-repo}, with a local clone to commit workflow files in. Tests
 * talk to {@code /repos/{owner}/example-repo/actions} as its owner unless they say otherwise.
 */
public abstract class ActionsTestSupport extends IntegrationTest {

  protected Bootstrap bootstrap;
  protected Token owner;
  protected String login;
  protected String repo;
  protected String actions;
  protected String url;
  protected String pat;
  protected LocalGit local;

  @BeforeEach
  void createRepository() {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    login = bootstrap.login(owner);
    assertThat(api().post("/user/repos", json("name", "example-repo"), bearer(owner)).status())
        .isEqualTo(201);
    repo = "/repos/" + login + "/example-repo";
    actions = repo + "/actions";
    pat = bootstrap.tokenFor(login, "repo");
    url = baseUrl() + "/" + login + "/example-repo.git";
    local = LocalGit.init();
  }

  @AfterEach
  void closeClone() {
    local.close();
  }

  /** Commits a file and pushes the branch; returns the commit. */
  protected String commit(String branch, String path, String content) throws Exception {
    String sha = local.commit(path, content, "Add " + path);
    push(branch);
    return sha;
  }

  protected void push(String branch) throws Exception {
    local.push(url, token(pat), "+refs/heads/" + branch + ":refs/heads/" + branch);
  }

  /** {@code POST …/workflows/{workflow}/dispatches} as the owner. */
  protected Api.Response dispatch(String workflow, String body) {
    return api().post(actions + "/workflows/" + workflow + "/dispatches", body, bearer(owner));
  }

  /** Dispatches on {@code ref}; returns the new run's ID. */
  protected long dispatched(String workflow, String ref) {
    Api.Response response = dispatch(workflow, json("ref", ref));
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json().get("workflow_run_id").asLong();
  }

  protected JsonNode run(long id) {
    Api.Response response = api().get(actions + "/runs/" + id, owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json();
  }
}
