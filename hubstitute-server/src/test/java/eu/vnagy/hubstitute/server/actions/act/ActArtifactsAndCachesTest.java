package eu.vnagy.hubstitute.server.actions.act;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.LocalGit.token;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import eu.vnagy.hubstitute.server.testsupport.Api;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.RefSpec;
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
    Api.Response org =
        api()
            .post(
                "/admin/organizations",
                json("login", "actions", "admin", login),
                bearer(bootstrap.admin()));
    assertThat(org.status()).as(org.body()).isEqualTo(201);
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
   * {@code actions/{name}}, with the tree of the upstream commit (fetched once, into the user's
   * cache) as its {@code main} and its {@code v4} tag: a mirror, as a user would seed it.
   */
  private void mirror(String name, String tag, String sha) throws Exception {
    Api.Response created = api().post("/orgs/actions/repos", json("name", name), bearer(owner));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    Path directory =
        Path.of(
            System.getProperty("user.home"), ".cache", "hubstitute", "actions", name + "-" + sha);
    try (Git git = upstream(directory, name, tag, sha)) {
      Repository repository = git.getRepository();
      ObjectId mirrored;
      try (RevWalk walk = new RevWalk(repository);
          ObjectInserter inserter = repository.newObjectInserter()) {
        RevCommit upstream = walk.parseCommit(ObjectId.fromString(sha));
        CommitBuilder commit = new CommitBuilder();
        commit.setTreeId(upstream.getTree());
        PersonIdent ident = new PersonIdent("Mirror", "mirror@example.com");
        commit.setAuthor(ident);
        commit.setCommitter(ident);
        commit.setMessage("Mirror of actions/" + name + "@" + tag + " (" + sha + ")\n");
        mirrored = inserter.insert(commit);
        inserter.flush();
      }
      git.push()
          .setRemote(baseUrl() + "/actions/" + name + ".git")
          .setCredentialsProvider(token(pat))
          .setRefSpecs(
              new RefSpec(mirrored.name() + ":refs/heads/main"),
              new RefSpec(mirrored.name() + ":refs/tags/v4"))
          .call();
    }
  }

  /** The upstream commit, fetched shallowly once. */
  private static synchronized Git upstream(Path directory, String name, String tag, String sha)
      throws IOException, GitAPIException {
    if (Files.isDirectory(directory)) {
      Git git = Git.open(directory.toFile());
      if (git.getRepository().getObjectDatabase().has(ObjectId.fromString(sha))) {
        return git;
      }
      git.close();
    }
    Files.createDirectories(directory);
    Git git = Git.init().setBare(true).setDirectory(directory.toFile()).call();
    git.fetch()
        .setRemote("https://github.com/actions/" + name + ".git")
        .setRefSpecs(new RefSpec(Constants.R_TAGS + tag + ":" + Constants.R_TAGS + tag))
        .setDepth(1)
        .call();
    ObjectId fetched = git.getRepository().resolve(Constants.R_TAGS + tag + "^{commit}");
    if (fetched == null || !fetched.name().equals(sha)) {
      git.close();
      throw new IllegalStateException(
          "actions/" + name + "@" + tag + " is " + fetched + ", not the pinned " + sha);
    }
    return git;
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
