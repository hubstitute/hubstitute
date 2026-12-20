package eu.vnagy.hubstitute.server.actions.act;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.LocalGit.token;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import eu.vnagy.hubstitute.server.testsupport.Sodium;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GHRepositoryPublicKey;
import tools.jackson.databind.JsonNode;

/**
 * A run gets its repository's and organisation's secrets and variables (DESIGN.md §8): repository
 * values win over organisation values of the same name, and secrets are masked in the log.
 */
@EnabledIf(value = ActTest.ENABLED, disabledReason = "the executor-act suite's")
class ActSecretsTest extends ActTest {

  private static final Duration RUN_TIMEOUT = Duration.ofMinutes(3);

  @Test
  void aRunSeesSecretsAndVariablesAndItsLogMasksTheSecrets() throws Exception {
    String org = bootstrap.organization("octo-org", login);
    Api.Response created =
        api().post("/orgs/" + org + "/repos", json("name", "example-repo"), bearer(owner));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    long repoId = created.json().get("id").asLong();
    String orgRepo = "/repos/" + org + "/example-repo";

    // A secret set with a real client, encrypted with libsodium.
    GHRepository repository = github(pat).getRepository(org + "/example-repo");
    GHRepositoryPublicKey key = repository.getPublicKey();
    repository.createSecret("API_KEY", Sodium.seal(key.getKey(), "it's a $ecret"), key.getKeyId());
    repository.createVariable("GREETING", "from the repository");
    JsonNode orgKey = api().get("/orgs/" + org + "/actions/secrets/public-key", owner).json();
    assertThat(
            api()
                .put(
                    "/orgs/" + org + "/actions/secrets/ORG_TOKEN",
                    json(
                        "encrypted_value",
                        Sodium.seal(orgKey.get("key").asString(), "org-wide"),
                        "key_id",
                        orgKey.get("key_id").asString(),
                        "visibility",
                        "selected",
                        "selected_repository_ids",
                        List.of(repoId)),
                    bearer(owner))
                .status())
        .isEqualTo(201);
    for (String[] variable :
        List.of(
            new String[] {"GREETING", "from the organization"},
            new String[] {"REGION", "eu-north"})) {
      assertThat(
              api()
                  .post(
                      "/orgs/" + org + "/actions/variables",
                      json("name", variable[0], "value", variable[1], "visibility", "all"),
                      bearer(owner))
                  .status())
          .isEqualTo(201);
    }

    try (LocalGit clone = LocalGit.init()) {
      clone.commit(
          ".github/workflows/config.yml",
          """
          name: Config
          on: workflow_dispatch
          defaults:
            run:
              shell: sh
          jobs:
            show:
              runs-on: ubuntu-latest
              env:
                GITHUB_TOKEN: ${{ secrets.GITHUB_TOKEN }}
              steps:
                - run: echo "vars ${{ vars.GREETING }} / ${{ vars.REGION }}"
                - name: Echo the secret
                  env:
                    API_KEY: ${{ secrets.API_KEY }}
                  run: echo "secret $API_KEY"
                - name: Digests
                  env:
                    API_KEY: ${{ secrets.API_KEY }}
                    ORG_TOKEN: ${{ secrets.ORG_TOKEN }}
                  run: |
                    printf %s "$API_KEY" | sha256sum
                    printf %s "$ORG_TOKEN" | sha256sum
                - name: The token can't read secrets
                  run: |
                    ! wget -q -O - --header "Authorization: Bearer $GITHUB_TOKEN" \\
                      "$GITHUB_API_URL/repos/$GITHUB_REPOSITORY/actions/secrets"
                    ! wget -q -O - --header "Authorization: Bearer $GITHUB_TOKEN" \\
                      "$GITHUB_API_URL/orgs/THE_ORG/actions/secrets"
          """
              .replace("THE_ORG", org),
          "Add the workflow");
      clone.push(
          baseUrl() + "/" + org + "/example-repo.git",
          token(pat),
          "refs/heads/main:refs/heads/main");
    }

    Api.Response dispatched =
        api()
            .post(
                orgRepo + "/actions/workflows/config.yml/dispatches",
                json("ref", "main"),
                bearer(owner));
    assertThat(dispatched.status()).as(dispatched.body()).isEqualTo(200);
    long runId = dispatched.json().get("workflow_run_id").asLong();

    JsonNode run =
        await()
            .atMost(RUN_TIMEOUT)
            .until(
                () -> api().get(orgRepo + "/actions/runs/" + runId, owner).json(),
                r -> r.get("status").asString().equals("completed"));
    String log = log(orgRepo, runId);
    assertThat(run.get("conclusion").asString()).as(log).isEqualTo("success");
    assertThat(log)
        .contains("vars from the repository / eu-north")
        .contains("secret ***")
        .contains(sha256("it's a $ecret"))
        .contains(sha256("org-wide"))
        .doesNotContain("$ecret")
        .doesNotContain("org-wide");
  }

  private static String sha256(String value) throws Exception {
    return java.util.HexFormat.of()
        .formatHex(
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
  }

  private String log(String repository, long runId) {
    StringBuilder log = new StringBuilder();
    for (JsonNode job :
        api().get(repository + "/actions/runs/" + runId + "/jobs", owner).json().get("jobs")) {
      String location =
          api()
              .get(repository + "/actions/jobs/" + job.get("id").asLong() + "/logs", owner)
              .header("Location");
      log.append(api().get(location.substring(location.indexOf("/_hubstitute/"))).body());
    }
    return log.toString();
  }
}
