package eu.vnagy.hubstitute.server.actions.act;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Sodium;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import tools.jackson.databind.JsonNode;

/**
 * {@code actions/create-github-app-token}, GitHub's own at a pinned commit, mints an installation
 * token in a workflow, which then comments on an issue in another repository as the app's bot
 * (DESIGN.md §5, "GitHub Apps").
 */
@EnabledIf(value = ActTest.ENABLED, disabledReason = "the executor-act suite's")
class ActAppTokenTest extends ActTest {

  @Test
  void aWorkflowMintsAnInstallationTokenAndCommentsAsTheAppsBot() throws Exception {
    mirror("create-github-app-token", "v3.5.0", "acaece7d8da19e4b5d04e168913c70a76932682e");
    String org = bootstrap.organization("octo-org", login);
    assertThat(
            api()
                .post(
                    "/orgs/" + org + "/repos",
                    json("name", "other", "private", true),
                    bearer(owner))
                .status())
        .isEqualTo(201);
    Api.Response issue =
        api().post("/repos/" + org + "/other/issues", json("title", "Deploy"), bearer(owner));
    assertThat(issue.status()).as(issue.body()).isEqualTo(201);
    Api.Response app =
        api()
            .post(
                "/_hubstitute/apps",
                json("name", "Release Bot", "owner", org, "permissions", Map.of("issues", "write")),
                bearer(bootstrap.admin()));
    assertThat(app.status()).as(app.body()).isEqualTo(201);
    String slug = app.json().get("slug").asString();
    assertThat(
            api()
                .post(
                    "/_hubstitute/apps/" + slug + "/installations",
                    json(
                        "account",
                        org,
                        "repository_selection",
                        "selected",
                        "repositories",
                        List.of("other")),
                    bearer(bootstrap.admin()))
                .status())
        .isEqualTo(201);
    // The app's ID in a variable, its key in a secret, as its README has it.
    assertThat(
            api()
                .post(
                    repo + "/actions/variables",
                    json("name", "APP_ID", "value", app.json().get("id").asString()),
                    bearer(owner))
                .status())
        .isEqualTo(201);
    JsonNode key = api().get(repo + "/actions/secrets/public-key", owner).json();
    assertThat(
            api()
                .put(
                    repo + "/actions/secrets/APP_KEY",
                    json(
                        "encrypted_value",
                        Sodium.seal(key.get("key").asString(), app.json().get("pem").asString()),
                        "key_id",
                        key.get("key_id").asString()),
                    bearer(owner))
                .status())
        .isEqualTo(201);
    commit(
        "main",
        ".github/workflows/comment.yml",
        """
        name: Comment
        on: workflow_dispatch
        jobs:
          comment:
            runs-on: ubuntu-latest
            steps:
              - uses: actions/create-github-app-token@v3
                id: app
                with:
                  app-id: ${{ vars.APP_ID }}
                  private-key: ${{ secrets.APP_KEY }}
                  owner: ORG
                  repositories: other
              - name: Comment
                shell: sh
                env:
                  TOKEN: ${{ steps.app.outputs.token }}
                  SLUG: ${{ steps.app.outputs.app-slug }}
                run: |
                  wget -q -O - --header "Authorization: Bearer $TOKEN" \\
                    --header "Content-Type: application/json" \\
                    --post-data "{\\"body\\":\\"Deployed by $SLUG\\"}" \\
                    "$GITHUB_API_URL/repos/ORG/other/issues/1/comments"
        """
            .replace("ORG", org));

    long id = dispatched("comment.yml", "main");

    JsonNode run =
        await()
            .atMost(Duration.ofMinutes(3))
            .until(() -> run(id), r -> r.get("status").asString().equals("completed"));
    String log = log(id);
    assertThat(run.get("conclusion").asString()).as(log).isEqualTo("success");
    JsonNode comments = api().get("/repos/" + org + "/other/issues/1/comments", owner).json();
    assertThat(comments).hasSize(1);
    assertThat(comments.get(0).get("body").asString()).isEqualTo("Deployed by " + slug);
    assertThat(comments.get(0).get("user").get("login").asString()).isEqualTo(slug + "[bot]");
    // Its post step revoked the token.
    assertThat(log).contains("Token revoked");
  }

  private String log(long runId) {
    StringBuilder log = new StringBuilder();
    for (JsonNode job : api().get(actions + "/runs/" + runId + "/jobs", owner).json().get("jobs")) {
      String location =
          api()
              .get(actions + "/jobs/" + job.get("id").asLong() + "/logs", owner)
              .header("Location");
      log.append(api().get(location.substring(location.indexOf("/_hubstitute/"))).body());
    }
    return log.toString();
  }
}
