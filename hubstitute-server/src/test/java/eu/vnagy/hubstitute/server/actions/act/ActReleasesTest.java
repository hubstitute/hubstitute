package eu.vnagy.hubstitute.server.actions.act;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import eu.vnagy.hubstitute.server.testsupport.Api;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.kohsuke.github.GHAsset;
import org.kohsuke.github.GHRelease;
import tools.jackson.databind.JsonNode;

/**
 * A workflow downloads a tool from another repository's release with its {@code GITHUB_TOKEN}, as
 * {@code curl -L -H "Accept: application/octet-stream"} does (DESIGN.md §5, "Releases (v1)").
 */
@EnabledIf(value = ActTest.ENABLED, disabledReason = "the executor-act suite's")
class ActReleasesTest extends ActTest {

  @Test
  void aWorkflowDownloadsAReleaseAssetOfAnotherRepository() throws Exception {
    assertThat(
            api()
                .post("/user/repos", json("name", "tools", "auto_init", true), bearer(owner))
                .status())
        .isEqualTo(201);
    GHRelease release =
        github(pat).getRepository(login + "/tools").createRelease("v1.2.3").create();
    GHAsset asset =
        release.uploadAsset(
            "tool.sh",
            new ByteArrayInputStream(
                "echo \"the tool, version $1\"\n".getBytes(StandardCharsets.UTF_8)),
            "application/x-sh");
    commit(
        "main",
        ".github/workflows/tool.yml",
        """
        name: Tool
        on: workflow_dispatch
        defaults:
          run:
            shell: sh
        jobs:
          use:
            runs-on: ubuntu-latest
            env:
              GITHUB_TOKEN: ${{ secrets.GITHUB_TOKEN }}
            steps:
              - run: |
                  wget -q -O tool.sh --header "Authorization: Bearer $GITHUB_TOKEN" \\
                    --header "Accept: application/octet-stream" \\
                    "$GITHUB_API_URL/repos/LOGIN/tools/releases/assets/ASSET"
                  sh tool.sh 1.2.3
        """
            .replace("LOGIN", login)
            .replace("ASSET", String.valueOf(asset.getId())));

    long id = dispatched("tool.yml", "main");

    JsonNode run =
        await()
            .atMost(Duration.ofMinutes(3))
            .until(() -> run(id), r -> r.get("status").asString().equals("completed"));
    String log = log(id);
    assertThat(run.get("conclusion").asString()).as(log).isEqualTo("success");
    assertThat(log).contains("the tool, version 1.2.3");
  }

  private String log(long runId) {
    StringBuilder log = new StringBuilder();
    for (JsonNode job : api().get(actions + "/runs/" + runId + "/jobs", owner).json().get("jobs")) {
      Api.Response redirect =
          api().get(actions + "/jobs/" + job.get("id").asLong() + "/logs", owner);
      String location = redirect.header("Location");
      log.append(api().get(location.substring(location.indexOf("/_hubstitute/"))).body());
    }
    return log.toString();
  }
}
