package eu.vnagy.hubstitute.server.actions.act;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import java.time.Duration;
import org.testcontainers.images.RemoteDockerImage;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;

/**
 * Jobs reach hubstitute at {@code server-host-alias} with git and curl too (DESIGN.md §8, "The
 * server's host name in jobs"), which resolve every {@code *.localhost} name to loopback themselves
 * and never read the {@code /etc/hosts} entry. Subclasses put hubstitute's external URL on a port
 * nothing answers at on {@code 127.0.0.1}: a {@link ServicePort} on {@code 127.0.0.2}, as a
 * Kubernetes service or an ingress in front of the pod.
 */
abstract class ServerHostAliasTestSupport extends ActTest {

  /** A job image with git (and BusyBox's wget, which reads {@code /etc/hosts}). */
  private static final String GIT_IMAGE = "docker.io/alpine/git:v2.56.1";

  /**
   * Runs a job, in a job container, that fetches a branch with git from {@code GITHUB_SERVER_URL},
   * as {@code actions/checkout} does with a {@code ref}, and calls the API with wget, and a job on
   * the runner image that calls the API with wget; returns their logs.
   */
  protected String fetchedThroughTheAlias() throws Exception {
    new RemoteDockerImage(DockerImageName.parse(GIT_IMAGE)).get();
    // main first: the first branch pushed becomes the default branch.
    commit("main", "release.txt", "the release\n");
    local.push(url, LocalGit.token(pat), "+refs/heads/main:refs/heads/release");
    local.commit("unreleased.txt", "not released\n", "Not on the release branch");
    commit(
        "main",
        ".github/workflows/fetch.yml",
        """
        name: Fetch
        on: workflow_dispatch
        defaults:
          run:
            shell: sh
        jobs:
          fetch:
            runs-on: ubuntu-latest
            container: GIT_IMAGE
            env:
              TOKEN: ${{ github.token }}
            steps:
              - run: |
                  echo "server: $GITHUB_SERVER_URL"
                  git init -q repository && cd repository
                  auth=$(printf 'x-access-token:%s' "$TOKEN" | base64 -w0)
                  git -c http.extraheader="AUTHORIZATION: basic $auth" fetch --depth 1 \\
                    "$GITHUB_SERVER_URL/$GITHUB_REPOSITORY" refs/heads/release
                  echo "fetched: $(git log -1 --format=%s FETCH_HEAD)"
              # BusyBox's wget, through the resolver: act gives a job container no --add-host.
              - run: |
                  wget -q -O - --header "Authorization: Bearer $TOKEN" \\
                    "$GITHUB_API_URL/repos/$GITHUB_REPOSITORY" | grep -o '"name":"example-repo"'
          call:
            runs-on: ubuntu-latest
            env:
              TOKEN: ${{ github.token }}
            steps:
              # Through the /etc/hosts entry, as Node.js does.
              - run: |
                  wget -q -O - --header "Authorization: Bearer $TOKEN" \\
                    "$GITHUB_API_URL/repos/$GITHUB_REPOSITORY/branches/release" \\
                    | grep -o '"name":"release"'
        """
            .replace("GIT_IMAGE", GIT_IMAGE));

    long id = dispatched("fetch.yml", "main");

    JsonNode run =
        await()
            .atMost(Duration.ofMinutes(3))
            .until(() -> run(id), r -> r.get("status").asString().equals("completed"));
    StringBuilder log = new StringBuilder();
    for (JsonNode job : api().get(actions + "/runs/" + id + "/jobs", owner).json().get("jobs")) {
      Api.Response redirect =
          api().get(actions + "/jobs/" + job.get("id").asLong() + "/logs", owner);
      String location = redirect.header("Location");
      log.append(api().get(location.substring(location.indexOf("/_hubstitute/"))).body());
    }
    assertThat(run.get("conclusion").asString()).as(log.toString()).isEqualTo("success");
    assertThat(log)
        .contains("fetched: Add release.txt\n")
        .contains("\"name\":\"example-repo\"")
        .contains("\"name\":\"release\"");
    return log.toString();
  }
}
