package eu.vnagy.hubstitute.server.repos;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.LocalGit.token;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.TransportException;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHBranch;
import org.kohsuke.github.GHRepository;
import org.kohsuke.github.GHTag;
import tools.jackson.databind.JsonNode;

/**
 * Git hosting over smart HTTP (DESIGN.md §7): clone, fetch and push with a token as the password,
 * and the REST API reading what was pushed. This is phase 3's "done when".
 */
class GitHostingTest extends IntegrationTest {

  private Bootstrap bootstrap;
  private Token owner;
  private String login;
  private String pat;

  @BeforeEach
  void setUp() {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    login = bootstrap.login(owner);
    pat = bootstrap.tokenFor(login, "repo");
  }

  private String createRepository(String name, boolean isPrivate) {
    Api.Response response =
        api().post("/user/repos", json("name", name, "private", isPrivate), bearer(owner));
    assertThat(response.status()).as(response.body()).isEqualTo(201);
    return response.json().get("clone_url").asString();
  }

  @Test
  void pushCloneAndReadBackThroughTheApi() throws Exception {
    String url = createRepository("example-repo", false);
    String feature;
    try (LocalGit local = LocalGit.init()) {
      local.commit("README.md", "# example-repo\n", "First commit");
      local.lightweightTag("v1.0");
      local.checkoutNewBranch("feature/greeting");
      feature = local.commit("hello.txt", "Hello\n", "Say hello");
      local.annotatedTag("v1.1");

      assertThat(
              local.push(url, token(pat), "refs/heads/*:refs/heads/*", "refs/tags/*:refs/tags/*"))
          .containsOnly(RemoteRefUpdate.Status.OK);
    }

    try (LocalGit clone = LocalGit.cloneFrom(url, token(pat))) {
      assertThat(clone.directory().resolve("README.md")).hasContent("# example-repo");
      assertThat(clone.git().getRepository().resolve("origin/feature/greeting").name())
          .isEqualTo(feature);
    }

    GHRepository repo = github(owner.serialize()).getRepository(login + "/example-repo");
    assertThat(repo.getBranches()).containsOnlyKeys("feature/greeting", "main");
    GHBranch branch = repo.getBranch("feature/greeting");
    assertThat(branch.getSHA1()).isEqualTo(feature);
    assertThat(repo.listTags().toList())
        .extracting(GHTag::getName, tag -> tag.getCommit().getSHA1())
        .containsExactly(tuple("v1.0", repo.getBranch("main").getSHA1()), tuple("v1.1", feature));
  }

  /** As on GitHub, the {@code .git} may be left out of the URL. */
  @Test
  void cloningWithoutTheGitSuffix() throws Exception {
    String url = createRepository("example-repo", false);
    pushOneCommit(url, token(pat));

    try (LocalGit clone =
        LocalGit.cloneFrom(url.substring(0, url.length() - ".git".length()), token(pat))) {
      assertThat(clone.directory().resolve("README.md")).exists();
    }
  }

  /** Anyone may clone a public repository, without credentials. */
  @Test
  void anonymousClonesOfPublicRepositories() throws Exception {
    String url = createRepository("example-repo", false);
    pushOneCommit(url, token(pat));

    try (LocalGit clone = LocalGit.cloneFrom(url, null)) {
      assertThat(clone.directory().resolve("README.md")).exists();
    }
  }

  /**
   * As on GitHub: without credentials, git is asked for some ({@code 401}); with credentials that
   * don't give access, the repository doesn't exist.
   */
  @Test
  void privateRepositoriesNeedAccess() throws Exception {
    String url = createRepository("example-repo", true);
    pushOneCommit(url, token(pat));
    String strangersPat = bootstrap.tokenFor(bootstrap.login(bootstrap.loggedInUser("stranger")));

    assertThatThrownBy(() -> LocalGit.cloneFrom(url, null))
        .isInstanceOf(GitAPIException.class)
        .hasStackTraceContaining("Authentication is required");
    assertThatThrownBy(() -> LocalGit.cloneFrom(url, token(strangersPat)))
        .isInstanceOf(GitAPIException.class)
        .hasStackTraceContaining("not found");
    try (LocalGit clone = LocalGit.cloneFrom(url, token(pat))) {
      assertThat(clone.directory().resolve("README.md")).exists();
    }
  }

  @Test
  void unknownRepositories() {
    assertThat(
            api()
                .get(
                    "/" + login + "/no-such-repo.git/info/refs?service=git-upload-pack",
                    basic("x-access-token", pat))
                .status())
        .isEqualTo(404);
    Api.Response anonymous =
        api().get("/" + login + "/no-such-repo.git/info/refs?service=git-upload-pack");
    assertThat(anonymous.status()).isEqualTo(401);
    assertThat(anonymous.header("WWW-Authenticate")).isEqualTo("Basic realm=\"hubstitute\"");
  }

  /** Pushing needs credentials and write access. */
  @Test
  void pushingNeedsWriteAccess() throws Exception {
    String url = createRepository("example-repo", false);
    String strangersPat = bootstrap.tokenFor(bootstrap.login(bootstrap.loggedInUser("stranger")));

    assertThatThrownBy(() -> pushOneCommit(url, null))
        .isInstanceOf(TransportException.class)
        .hasMessageContaining("Authentication is required");
    assertThatThrownBy(() -> pushOneCommit(url, token(strangersPat)))
        .isInstanceOf(TransportException.class)
        .hasMessageContaining("git-receive-pack not permitted");
    Api.Response refused =
        api()
            .get(
                "/" + login + "/example-repo.git/info/refs?service=git-receive-pack",
                basic("x-access-token", strangersPat));
    assertThat(refused.status()).isEqualTo(403);
    assertThat(refused.body()).contains("Permission to " + login + "/example-repo.git denied to");
  }

  /** Organisation members have write access. */
  @Test
  void membersPushToOrganisationRepositories() throws Exception {
    Token member = bootstrap.loggedInUser("member");
    String memberLogin = bootstrap.login(member);
    String org = bootstrap.organization("octo-org", login);
    bootstrap.addMember(org, memberLogin, "member");
    Api.Response created =
        api().post("/orgs/" + org + "/repos", json("name", "example-repo"), bearer(owner));
    String url = created.json().get("clone_url").asString();

    assertThat(pushOneCommit(url, token(bootstrap.tokenFor(memberLogin))))
        .containsOnly(RemoteRefUpdate.Status.OK);
  }

  @Test
  void invalidCredentials() throws Exception {
    String url = createRepository("example-repo", false);

    assertThatThrownBy(() -> pushOneCommit(url, token("gho_" + "0".repeat(36))))
        .isInstanceOf(TransportException.class)
        .hasMessageContaining("not authorized");
    Api.Response response =
        api()
            .get(
                "/" + login + "/example-repo.git/info/refs?service=git-receive-pack",
                basic("x-access-token", "gho_" + "0".repeat(36)));
    assertThat(response.status()).isEqualTo(401);
    assertThat(response.header("WWW-Authenticate")).isEqualTo("Basic realm=\"hubstitute\"");
  }

  /**
   * Git clients send credentials in different shapes: a token as the password (any username), a
   * token as the username without a password ({@code https://<token>@host/…}), or an OIDC JWT.
   * Malformed Basic credentials are no credentials.
   */
  @Test
  void credentialShapes() throws Exception {
    String url = createRepository("example-repo", true);
    String refs = "/" + login + "/example-repo.git/info/refs?service=git-upload-pack";

    assertThat(api().get(refs, basic("anything", pat)).status()).isEqualTo(200);
    assertThat(api().get(refs, basic(pat, "")).status()).isEqualTo(200);
    assertThat(api().get(refs, "Authorization", "Basic " + encode(pat)).status()).isEqualTo(200);
    assertThat(api().get(refs, basic("x-access-token", owner.serialize())).status()).isEqualTo(200);
    assertThat(api().get(refs, "Authorization", "Basic not-base64!").status()).isEqualTo(401);
    assertThat(api().get(refs, basic("", "")).status()).isEqualTo(401);
    assertThat(pushOneCommit(url, new UsernamePasswordCredentialsProvider(pat, "")))
        .containsOnly(RemoteRefUpdate.Status.OK);
  }

  /** Basic credentials only count for git: the REST API wants a token or a JWT. */
  @Test
  void basicCredentialsDontWorkForTheApi() {
    Api.Response response = api().get("/user", basic("x-access-token", pat));

    assertThat(response.status()).isEqualTo(401);
  }

  /**
   * The first branch pushed into an empty repository becomes its default branch, unless the default
   * branch itself is pushed, as on GitHub.
   */
  @Test
  void theFirstPushedBranchBecomesTheDefault() throws Exception {
    String url = createRepository("example-repo", false);
    try (LocalGit local = LocalGit.init()) {
      local.commit("README.md", "# example-repo\n", "First commit");
      local.push(url, token(pat), "refs/heads/main:refs/heads/develop");
      local.push(url, token(pat), "refs/heads/main:refs/heads/main");
    }

    JsonNode repo = api().get("/repos/" + login + "/example-repo", owner).json();
    assertThat(repo.get("default_branch").asString()).isEqualTo("develop");
    assertThat(repo.get("pushed_at").asString())
        .isGreaterThanOrEqualTo(repo.get("created_at").asString());
    JsonNode changed =
        api()
            .patch(
                "/repos/" + login + "/example-repo", json("default_branch", "main"), bearer(owner))
            .json();
    assertThat(changed.get("default_branch").asString()).isEqualTo("main");
  }

  /** Pushing only tags into an empty repository leaves its default branch as it is. */
  @Test
  void pushingOnlyTags() throws Exception {
    String url = createRepository("example-repo", false);
    try (LocalGit local = LocalGit.init()) {
      local.commit("README.md", "# example-repo\n", "First commit");
      local.lightweightTag("v1.0");
      local.push(url, token(pat), "refs/tags/v1.0:refs/tags/v1.0");
    }

    JsonNode repo = api().get("/repos/" + login + "/example-repo", owner).json();
    assertThat(repo.get("default_branch").asString()).isEqualTo("main");
    assertThat(api().get("/repos/" + login + "/example-repo/tags", owner).json()).hasSize(1);
  }

  /** Force pushes and branch deletions are allowed: hubstitute has no branch protection. */
  @Test
  void forcePushesAndDeletions() throws Exception {
    String url = createRepository("example-repo", false);
    try (LocalGit local = LocalGit.init()) {
      local.commit("README.md", "one\n", "One");
      local.push(
          url, token(pat), "refs/heads/main:refs/heads/main", "refs/heads/main:refs/heads/old");
      local.git().commit().setAmend(true).setMessage("Rewritten").setSign(false).call();

      assertThat(local.push(url, token(pat), "+refs/heads/main:refs/heads/main", ":refs/heads/old"))
          .containsOnly(RemoteRefUpdate.Status.OK);
    }

    assertThat(github(owner.serialize()).getRepository(login + "/example-repo").getBranches())
        .containsOnlyKeys("main");
  }

  /** An archived repository refuses pushes, with GitHub's message. */
  @Test
  void archivedRepositoriesAreReadOnly() throws Exception {
    String url = createRepository("example-repo", false);
    pushOneCommit(url, token(pat));
    api().patch("/repos/" + login + "/example-repo", json("archived", true), bearer(owner));

    assertThatThrownBy(() -> pushOneCommit(url, token(pat)))
        .isInstanceOf(TransportException.class)
        .hasMessageContaining("git-receive-pack not permitted");
    Api.Response refused =
        api()
            .get(
                "/" + login + "/example-repo.git/info/refs?service=git-receive-pack",
                basic("x-access-token", pat));
    assertThat(refused.status()).isEqualTo(403);
    assertThat(refused.body()).contains("This repository was archived so it is read-only.");
    try (LocalGit clone = LocalGit.cloneFrom(url, token(pat))) {
      assertThat(clone.directory().resolve("README.md")).exists();
    }
  }

  /** Commit authors are GitHub users when their email address belongs to one. */
  @Test
  void commitAuthorsAreUsers() throws Exception {
    Token alice = Token.forUser("alice-" + login).claim("email", LocalGit.AUTHOR.getEmailAddress());
    bootstrap.login(alice);
    String url = createRepository("example-repo", false);
    pushOneCommit(url, token(pat));

    JsonNode commit =
        api().get("/repos/" + login + "/example-repo/branches/main", owner).json().get("commit");

    assertThat(commit.get("author").get("login").asString()).isEqualTo("alice-" + login);
    assertThat(commit.get("commit").get("author").get("email").asString())
        .isEqualTo(LocalGit.AUTHOR.getEmailAddress());
    assertThat(commit.get("commit").get("author").get("date").asString())
        .isEqualTo("2026-01-02T03:04:05Z");
  }

  /** Smart HTTP only: the old "dumb" protocol isn't served. */
  @Test
  void theDumbProtocolIsntServed() {
    createRepository("example-repo", false);

    Api.Response response = api().get("/" + login + "/example-repo.git/info/refs");

    assertThat(response.status()).isNotEqualTo(200);
  }

  private List<RemoteRefUpdate.Status> pushOneCommit(String url, CredentialsProvider credentials)
      throws GitAPIException {
    try (LocalGit local = LocalGit.init()) {
      local.commit("README.md", "# example-repo\n", "First commit " + System.nanoTime());
      return local.push(url, credentials, "+refs/heads/main:refs/heads/main");
    }
  }

  private static String[] basic(String user, String password) {
    return new String[] {"Authorization", "Basic " + encode(user + ":" + password)};
  }

  private static String encode(String value) {
    return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
  }
}
