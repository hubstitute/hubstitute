package eu.vnagy.hubstitute.server.pulls;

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
 * A repository with a pushed {@code main}, and a local clone to make branches in. Tests talk to
 * {@code /repos/{owner}/example-repo} as its owner unless they say otherwise.
 */
abstract class PullRequestTestSupport extends IntegrationTest {

  Bootstrap bootstrap;
  Token owner;
  String login;
  String repo;
  String url;
  String pat;
  String initial;
  LocalGit local;

  @BeforeEach
  void createRepository() throws Exception {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    login = bootstrap.login(owner);
    assertThat(api().post("/user/repos", json("name", "example-repo"), bearer(owner)).status())
        .isEqualTo(201);
    repo = "/repos/" + login + "/example-repo";
    pat = bootstrap.tokenFor(login, "repo");
    url = baseUrl() + "/" + login + "/example-repo.git";
    local = LocalGit.init();
    initial = local.commit("README.md", "# Example\n", "Initial commit");
    push("main");
  }

  @AfterEach
  void closeClone() {
    local.close();
  }

  /** A new branch from where the clone is, with one commit, pushed. Returns the commit. */
  String branch(String name, String path, String content, String message) throws Exception {
    local.checkoutNewBranch(name);
    String sha = local.commit(path, content, message);
    push(name);
    return sha;
  }

  void push(String branch) throws Exception {
    local.push(url, token(pat), "+refs/heads/" + branch + ":refs/heads/" + branch);
  }

  Api.Response create(String head, String base, Object... more) {
    Object[] fields = new Object[4 + more.length];
    fields[0] = "head";
    fields[1] = head;
    fields[2] = "base";
    fields[3] = base;
    System.arraycopy(more, 0, fields, 4, more.length);
    return api().post(repo + "/pulls", json(fields), bearer(owner));
  }

  /** A pull request from {@code head} into {@code main}, titled after the branch. */
  JsonNode open(String head) {
    Api.Response response = create(head, "main", "title", head);
    assertThat(response.status()).as(response.body()).isEqualTo(201);
    return response.json();
  }

  JsonNode get(int number) {
    Api.Response response = api().get(repo + "/pulls/" + number, owner);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json();
  }

  /** A {@code 422} with one {@code custom} error with that message. */
  static void assertCustom(Api.Response response, String message) {
    assertThat(response.status()).as(response.body()).isEqualTo(422);
    JsonNode error = response.json().get("errors").get(0);
    assertThat(error.get("resource").asString()).isEqualTo("PullRequest");
    assertThat(error.get("code").asString()).isEqualTo("custom");
    assertThat(error.get("message").asString()).isEqualTo(message);
  }
}
