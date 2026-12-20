package eu.vnagy.hubstitute.server.actions.act;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import eu.vnagy.hubstitute.server.testsupport.Api;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import tools.jackson.databind.JsonNode;

/**
 * {@code actions/upload-artifact}, {@code actions/download-artifact} and {@code actions/cache}
 * work: act's artifact and cache servers are on (DESIGN.md §8, "hubstitute-executor-act"). The
 * actions are GitHub's own, at pinned commits, seeded as mirrors in hubstitute as a user would.
 */
@EnabledIf(value = ActTest.ENABLED, disabledReason = "the executor-act suite's")
class ActArtifactsAndCachesTest extends ActTest {

  @Test
  void aWorkflowUploadsAndDownloadsAnArtifactAndSavesAndRestoresACache() throws Exception {
    mirror("upload-artifact", "v4.6.2", "ea165f8d65b6e75b540449e92b4886f43607fa02");
    mirror("download-artifact", "v4.3.0", "d3f86a106a0bac45b974a628896c90dbdf5c8093");
    mirror("cache", "v4.3.0", "0057852bfaa89a56745cba8c7296529d2fc39830");
    commit(
        "main",
        ".github/workflows/build.yml",
        """
        name: Build
        on: workflow_dispatch
        defaults:
          run:
            shell: sh
        jobs:
          produce:
            runs-on: ubuntu-latest
            steps:
              # actions/cache needs GNU tar, as GitHub's runners have; Alpine's is BusyBox's.
              - run: apk add --no-cache tar
              - run: mkdir -p out cached && echo "the report" > out/report.txt
              - uses: actions/cache@v4
                id: cache
                with:
                  path: cached
                  key: data-${{ github.run_id }}
              - run: test "${{ steps.cache.outputs.cache-hit }}" != true
              - run: echo "the cached data" > cached/data.txt
              - uses: actions/upload-artifact@v4
                with:
                  name: report
                  path: out/report.txt
          consume:
            runs-on: ubuntu-latest
            needs: produce
            steps:
              - run: apk add --no-cache tar
              - uses: actions/download-artifact@v4
                with:
                  name: report
                  path: downloaded
              - run: cat downloaded/report.txt
              - uses: actions/cache@v4
                id: cache
                with:
                  path: cached
                  key: data-${{ github.run_id }}
              - run: test "${{ steps.cache.outputs.cache-hit }}" = true
              - run: cat cached/data.txt
        """);

    long id = dispatched("build.yml", "main");

    JsonNode run =
        await()
            .atMost(Duration.ofMinutes(5))
            .until(() -> run(id), r -> r.get("status").asString().equals("completed"));
    String log = log(id);
    assertThat(run.get("conclusion").asString()).as(log).isEqualTo("success");
    assertThat(log).contains("the report").contains("the cached data");
  }

  /**
   * v6 of {@code actions/upload-artifact} and {@code actions/download-artifact}, with an artifact
   * of two search paths: their root is the paths' common ancestor.
   */
  @Test
  void aWorkflowUploadsAndDownloadsAMultiFileArtifactWithV6() throws Exception {
    mirror("upload-artifact", "v6.0.0", "b7c566a772e6b6bfb58ed0dc250532a479d7789f");
    mirror("download-artifact", "v6.0.0", "018cc2cf5baa6db3ef3c5f8a56943fffe632ef53");
    commit(
        "main",
        ".github/workflows/v6.yml",
        """
        name: V6
        on: workflow_dispatch
        defaults:
          run:
            shell: sh
        jobs:
          produce:
            runs-on: ubuntu-latest
            steps:
              - run: mkdir -p /tmp/out/a /tmp/out/b && echo first > /tmp/out/a/1.txt && echo second > /tmp/out/b/2.txt
              - uses: actions/upload-artifact@v6
                with:
                  name: both
                  path: |
                    /tmp/out/a
                    /tmp/out/b
          consume:
            runs-on: ubuntu-latest
            needs: produce
            steps:
              - uses: actions/download-artifact@v6
                with:
                  name: both
                  path: downloaded
              - run: echo "got $(cat downloaded/a/1.txt) and $(cat downloaded/b/2.txt)"
        """);

    long id = dispatched("v6.yml", "main");

    JsonNode run =
        await()
            .atMost(Duration.ofMinutes(5))
            .until(() -> run(id), r -> r.get("status").asString().equals("completed"));
    String log = log(id);
    assertThat(run.get("conclusion").asString()).as(log).isEqualTo("success");
    assertThat(log).contains("got first and second");
  }

  private String log(long runId) {
    StringBuilder log = new StringBuilder();
    for (JsonNode job : api().get(actions + "/runs/" + runId + "/jobs", owner).json().get("jobs")) {
      Api.Response redirect =
          api().get(actions + "/jobs/" + job.get("id").asLong() + "/logs", owner);
      log.append(api().get(redirect.header("Location").substring(baseUrl().length())).body());
    }
    return log.toString();
  }
}
