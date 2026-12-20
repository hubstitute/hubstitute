package eu.vnagy.hubstitute.server;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IdentityProvider;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import eu.vnagy.hubstitute.server.testsupport.ServerImage;
import eu.vnagy.hubstitute.server.testsupport.TestInfrastructure;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

/**
 * The image with {@code HUBSTITUTE_EXECUTOR=act}, as it runs in Kubernetes (DESIGN.md §11): act,
 * shipped in the image, starts jobs in a Docker-in-Docker sidecar, and the jobs reach hubstitute
 * and a neighbouring service by their DNS names.
 */
@Testcontainers
class DockerImageActIT {

  /** The job image, as in the act suite: small, with Node for JavaScript actions. */
  private static final String JOB_IMAGE = "docker.io/library/node:24-alpine3.23";

  private static final Network NETWORK = Network.newNetwork();

  static {
    org.testcontainers.Testcontainers.exposeHostPorts(IdentityProvider.port());
  }

  @Container
  private static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer(TestInfrastructure.POSTGRES_IMAGE)
          .withNetwork(NETWORK)
          .withNetworkAliases("postgres");

  /** The container runtime for jobs: privileged, as the Kubernetes sidecar. */
  @Container
  private static final GenericContainer<?> DIND =
      new GenericContainer<>(TestInfrastructure.DIND_IMAGE)
          .withNetwork(NETWORK)
          .withNetworkAliases("dind")
          .withPrivilegedMode(true)
          .withEnv("DOCKER_TLS_CERTDIR", "")
          .waitingFor(Wait.forLogMessage(".*API listen on \\[::\\]:2375.*", 1));

  /** A service the workflow calls by its DNS name, as it would a cluster service. */
  @Container
  private static final GenericContainer<?> BACKEND =
      new GenericContainer<>(JOB_IMAGE)
          .withNetwork(NETWORK)
          .withNetworkAliases("backend")
          .withCommand(
              "node",
              "-e",
              "require('http').createServer((q, r) => r.end('hello from the backend'))"
                  + ".listen(8080)")
          .waitingFor(Wait.forListeningPort())
          .withExposedPorts(8080);

  @Container
  private static final GenericContainer<?> HUBSTITUTE =
      new GenericContainer<>(ServerImage.build())
          .withNetwork(NETWORK)
          .withNetworkAliases("hubstitute")
          .dependsOn(POSTGRES, DIND)
          .withEnv("HUBSTITUTE_EXECUTOR", "act")
          .withEnv("HUBSTITUTE_EXECUTOR_ACT_DOCKER_HOST", "tcp://dind:2375")
          .withEnv("HUBSTITUTE_EXECUTOR_ACT_PLATFORMS", "ubuntu-latest=" + JOB_IMAGE)
          .withEnv("HUBSTITUTE_EXTERNAL_URL", "http://hubstitute:8080")
          .withEnv("SPRING_DATASOURCE_URL", "jdbc:postgresql://postgres:5432/test")
          .withEnv("SPRING_DATASOURCE_USERNAME", "test")
          .withEnv("SPRING_DATASOURCE_PASSWORD", "test")
          .withEnv("HUBSTITUTE_AUTH_ISSUER_URI", IdentityProvider.issuerUrl())
          .withEnv(
              "HUBSTITUTE_AUTH_JWK_SET_URI",
              IdentityProvider.jwksUrl().replace("localhost", "host.testcontainers.internal"))
          .withExposedPorts(8080)
          .waitingFor(Wait.forHttp("/_hubstitute/health/readiness").forStatusCode(200));

  private static String baseUrl() {
    return "http://" + HUBSTITUTE.getHost() + ":" + HUBSTITUTE.getMappedPort(8080);
  }

  @Test
  void aWorkflowRunsInTheSidecarAndReachesServicesByName() throws Exception {
    Api api = new Api(baseUrl());
    assertThat(HUBSTITUTE.getLogs()).contains("Workflow runs go to the act executor");
    Bootstrap bootstrap = new Bootstrap(api);
    Token owner = bootstrap.loggedInUser("owner");
    String login = bootstrap.login(owner);
    assertThat(api.post("/user/repos", json("name", "example-repo"), bearer(owner)).status())
        .isEqualTo(201);
    String repo = "/repos/" + login + "/example-repo";
    try (LocalGit local = LocalGit.init()) {
      local.commit(
          ".github/workflows/ci.yml",
          """
          name: CI
          on: workflow_dispatch
          jobs:
            call:
              runs-on: ubuntu-latest
              steps:
                - name: Call the backend
                  shell: sh
                  run: wget -q -O - http://backend:8080/ | grep 'hello from the backend'
                - name: Call hubstitute
                  shell: sh
                  run: |
                    wget -q -O - --header "Authorization: Bearer $TOKEN" \\
                      "$GITHUB_API_URL/repos/$GITHUB_REPOSITORY" | grep '"name":"example-repo"'
                  env:
                    TOKEN: ${{ github.token }}
          """,
          "CI");
      local.push(
          baseUrl() + "/" + login + "/example-repo.git",
          LocalGit.token(bootstrap.tokenFor(login, "repo")),
          "+refs/heads/main:refs/heads/main");
    }

    assertThat(
            api.post(
                    repo + "/actions/workflows/ci.yml/dispatches",
                    json("ref", "main"),
                    bearer(owner))
                .status())
        .isEqualTo(200);

    JsonNode run =
        await()
            .atMost(Duration.ofMinutes(5))
            .pollInterval(Duration.ofSeconds(1))
            .until(
                () -> api.get(repo + "/actions/runs", owner).json().get("workflow_runs").get(0),
                r -> r != null && r.get("status").asString().equals("completed"));
    assertThat(run.get("conclusion").asString())
        .as(() -> log(api, repo, owner, run.get("id").asLong()))
        .isEqualTo("success");
    // Nothing failed for want of a writable home directory.
    assertThat(HUBSTITUTE.getLogs()).doesNotContain("Creating directories for");
  }

  private static String log(Api api, String repo, Token owner, long runId) {
    StringBuilder log = new StringBuilder();
    for (JsonNode job :
        api.get(repo + "/actions/runs/" + runId + "/jobs", owner).json().get("jobs")) {
      String location =
          api.get(repo + "/actions/jobs/" + job.get("id").asLong() + "/logs", owner)
              .header("Location");
      log.append(api.get(location.substring(location.indexOf("/_hubstitute/"))).body());
    }
    return log.toString();
  }
}
