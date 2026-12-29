package eu.vnagy.hubstitute.server.actions;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIf;
import tools.jackson.databind.JsonNode;

/**
 * Turning Actions off and on for a repository, in the main suite: runs stay {@code queued}, so what
 * an event triggered is what the runs list shows.
 */
@DisabledIf(
    value = eu.vnagy.hubstitute.server.actions.act.ActTest.ENABLED,
    disabledReason = "runs stay queued only without an executor")
class ActionsPermissionsTest extends ActionsTestSupport {

  private static final String JOBS = "jobs:\n  noop:\n    runs-on: ubuntu-latest\n    steps: []\n";

  private static final String DISABLED = "Actions has been disabled for this repository.";

  @Test
  void getReflectsPut() {
    // New repositories have Actions enabled, for every action.
    JsonNode initial = permissions(owner);
    assertThat(initial.get("enabled").asBoolean()).isTrue();
    assertThat(initial.get("allowed_actions").asString()).isEqualTo("all");
    assertThat(initial.get("sha_pinning_required").asBoolean()).isFalse();
    assertThat(initial.has("selected_actions_url")).isFalse();

    assertThat(put(json("enabled", false), owner).status()).isEqualTo(204);
    JsonNode disabled = permissions(owner);
    assertThat(disabled.get("enabled").asBoolean()).isFalse();
    assertThat(disabled.get("allowed_actions").asString()).isEqualTo("all");

    // allowed_actions and sha_pinning_required are stored, not enforced.
    Api.Response selected =
        put(
            json("enabled", true, "allowed_actions", "selected", "sha_pinning_required", true),
            owner);
    assertThat(selected.status()).as(selected.body()).isEqualTo(204);
    JsonNode enabled = permissions(owner);
    assertThat(enabled.get("enabled").asBoolean()).isTrue();
    assertThat(enabled.get("allowed_actions").asString()).isEqualTo("selected");
    assertThat(enabled.get("sha_pinning_required").asBoolean()).isTrue();
    assertThat(enabled.get("selected_actions_url").asString())
        .endsWith(actions + "/permissions/selected-actions");

    // What a request leaves out keeps its value.
    assertThat(put(json("enabled", true, "allowed_actions", "local_only"), owner).status())
        .isEqualTo(204);
    JsonNode localOnly = permissions(owner);
    assertThat(localOnly.get("allowed_actions").asString()).isEqualTo("local_only");
    assertThat(localOnly.get("sha_pinning_required").asBoolean()).isTrue();
  }

  @Test
  void invalidRequestsChangeNothing() {
    assertThat(put(json("allowed_actions", "all"), owner).status()).isEqualTo(422);
    assertThat(put(json("enabled", "false"), owner).status()).isEqualTo(422);
    assertThat(put(json("enabled", false, "allowed_actions", "some"), owner).status())
        .isEqualTo(422);
    assertThat(put(json("enabled", false, "sha_pinning_required", 1), owner).status())
        .isEqualTo(422);
    assertThat(put("[]", owner).status()).isEqualTo(400);

    assertThat(permissions(owner).get("enabled").asBoolean()).isTrue();
  }

  @Test
  void onlyAdminsMayReadOrChangeThem() {
    // Anyone may read a public repository, but not its Actions permissions.
    Token reader = bootstrap.loggedInUser("reader");
    Api.Response get = api().get(actions + "/permissions", reader);
    assertThat(get.status()).isEqualTo(403);
    assertThat(get.json().get("message").asString())
        .isEqualTo("Must have admin rights to Repository.");
    assertThat(put(json("enabled", false), reader).status()).isEqualTo(403);
    assertThat(api().put(actions + "/permissions", json("enabled", false)).status()).isEqualTo(401);

    // An organisation's members may push to its repositories, but only its owners administer
    // them.
    String org = bootstrap.organization("octo-org", login);
    Token member = bootstrap.loggedInUser("member");
    bootstrap.addMember(org, bootstrap.login(member), "member");
    assertThat(
            api()
                .post("/orgs/" + org + "/repos", json("name", "example-repo"), bearer(owner))
                .status())
        .isEqualTo(201);
    String orgActions = "/repos/" + org + "/example-repo/actions/permissions";
    Api.Response memberPut = api().put(orgActions, json("enabled", false), bearer(member));
    assertThat(memberPut.status()).isEqualTo(403);
    assertThat(memberPut.json().get("message").asString())
        .isEqualTo("Must have admin rights to Repository.");
    assertThat(api().get(orgActions, member).status()).isEqualTo(403);
    assertThat(api().put(orgActions, json("enabled", false), bearer(owner)).status())
        .isEqualTo(204);

    // A private repository is not found for others.
    assertThat(api().patch(repo, json("private", true), bearer(owner)).status()).isEqualTo(200);
    assertThat(api().get(actions + "/permissions", reader).status()).isEqualTo(404);
  }

  /**
   * Events while Actions is disabled are dropped, not queued: turning it on again doesn't run
   * anything for them.
   */
  @Test
  void eventsWhileDisabledStartNoRuns() throws Exception {
    commit("main", ".github/workflows/issues.yml", "name: Issues\non: issues\n" + JOBS);
    assertThat(put(json("enabled", false), owner).status()).isEqualTo(204);

    commit("main", ".github/workflows/push.yml", "name: Push\non: push\n" + JOBS);
    assertThat(
            api().post(repo + "/issues", json("title", "While disabled"), bearer(owner)).status())
        .isEqualTo(201);
    assertThat(runs()).isEmpty();

    assertThat(put(json("enabled", true), owner).status()).isEqualTo(204);
    assertThat(runs()).isEmpty();
    String second = commit("main", "README.md", "hello\n");

    JsonNode runs = runs();
    assertThat(names(runs)).containsExactly("Push");
    assertThat(runs.get(0).get("head_sha").asString()).isEqualTo(second);
  }

  /**
   * Dispatching and re-running are refused while Actions is disabled. GitHub's docs don't say what
   * happens to runs that exist when Actions is disabled; here they go on as they would, and may
   * still be cancelled.
   */
  @Test
  void dispatchingAndReRunningAreRefusedWhileExistingRunsGoOn() throws Exception {
    commit("main", ".github/workflows/ci.yml", "name: CI\non: workflow_dispatch\n" + JOBS);
    long completed = dispatched("ci.yml", "main");
    cancel(completed);
    long queued = dispatched("ci.yml", "main");

    assertThat(put(json("enabled", false), owner).status()).isEqualTo(204);

    Api.Response dispatch = dispatch("ci.yml", json("ref", "main"));
    assertThat(dispatch.status()).isEqualTo(422);
    assertThat(dispatch.json().get("message").asString()).isEqualTo(DISABLED);
    Api.Response rerun = api().post(actions + "/runs/" + completed + "/rerun", "{}", bearer(owner));
    assertThat(rerun.status()).isEqualTo(422);
    assertThat(rerun.json().get("message").asString()).isEqualTo(DISABLED);
    assertThat(run(completed).get("run_attempt").asInt()).isEqualTo(1);

    assertThat(run(queued).get("status").asString()).isEqualTo("queued");
    cancel(queued);
    assertThat(run(queued).get("conclusion").asString()).isEqualTo("cancelled");

    assertThat(put(json("enabled", true), owner).status()).isEqualTo(204);
    assertThat(dispatch("ci.yml", json("ref", "main")).status()).isEqualTo(200);
    assertThat(api().post(actions + "/runs/" + completed + "/rerun", "{}", bearer(owner)).status())
        .isEqualTo(201);
  }

  private JsonNode permissions(Token as) {
    Api.Response response = api().get(actions + "/permissions", as);
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    return response.json();
  }

  private Api.Response put(String body, Token as) {
    return api().put(actions + "/permissions", body, bearer(as));
  }

  private void cancel(long id) {
    assertThat(api().post(actions + "/runs/" + id + "/cancel", "{}", bearer(owner)).status())
        .isEqualTo(202);
  }

  private JsonNode runs() {
    return api().get(actions + "/runs", owner).json().get("workflow_runs");
  }

  private static List<String> names(JsonNode runs) {
    List<String> names = new ArrayList<>();
    runs.forEach(run -> names.add(run.get("name").asString()));
    return names;
  }
}
