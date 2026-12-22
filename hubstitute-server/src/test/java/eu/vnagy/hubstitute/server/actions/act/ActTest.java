package eu.vnagy.hubstitute.server.actions.act;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.actions.ActionsTestSupport;
import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.GZIPInputStream;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.images.RemoteDockerImage;
import org.testcontainers.utility.DockerImageName;

/**
 * The executor-act suite (DESIGN.md §10): the application with executor-act, running tiny
 * alpine-based workflows. Only this suite's Surefire execution has executor-act on the classpath.
 *
 * <p>act is a pinned release, downloaded once (checked against its SHA-256) into {@code
 * ~/.cache/hubstitute}; the job image is pulled once, so runs need no network. Actions hubstitute
 * doesn't have come from a {@link FallbackGitServer}, not github.com.
 *
 * <p>Subclasses are annotated {@code @EnabledIf(ActTest.ENABLED)} (conditions aren't inherited), so
 * that running them with {@code -Dtest} skips them in the main suite.
 */
public abstract class ActTest extends ActionsTestSupport {

  private static final String VERSION = "0.2.99";
  private static final String ARCHIVE =
      "https://github.com/nektos/act/releases/download/v" + VERSION + "/act_Linux_x86_64.tar.gz";
  private static final String SHA256 =
      "244abf6b011257ae959be907d618a8243863991020190c9107e151b545e32cdd";

  /**
   * The job image: small, with a shell and {@code wget}, and with Node.js for JavaScript actions
   * such as {@code actions/upload-artifact}.
   */
  protected static final String IMAGE = "docker.io/library/node:24-alpine3.23";

  /** For {@code @EnabledIf}: whether this suite has act. */
  public static final String ENABLED =
      "eu.vnagy.hubstitute.server.actions.act.ActTest#actIsOnTheClasspath";

  public static boolean actIsOnTheClasspath() {
    try {
      Class.forName("eu.vnagy.hubstitute.executor.act.ActExecutor");
      return true;
    } catch (ClassNotFoundException e) {
      return false;
    }
  }

  @DynamicPropertySource
  static void actProperties(DynamicPropertyRegistry registry) {
    if (!actIsOnTheClasspath()) {
      return;
    }
    Path act = act();
    new RemoteDockerImage(DockerImageName.parse(IMAGE)).get();
    String dockerHost =
        DockerClientFactory.instance().getTransportConfig().getDockerHost().toString();
    registry.add("hubstitute.executor.act.binary", act::toString);
    registry.add("hubstitute.executor.act.platforms", () -> "ubuntu-latest=" + IMAGE);
    registry.add("hubstitute.executor.act.pull", () -> "false");
    // A test class can put something in front, with hubstitute.test.docker-host.
    registry.add(
        "hubstitute.executor.act.docker-host",
        () -> "${hubstitute.test.docker-host:" + dockerHost + "}");
    // Actions hubstitute doesn't have come from a local stand-in for github.com: no network. A
    // test class turns it off with @TestPropertySource("hubstitute.test.fallback-action-url=").
    registry.add(
        "hubstitute.executor.act.fallback-action-url",
        () -> "${hubstitute.test.fallback-action-url:" + FallbackGitServer.instance().url() + "}");
    // The main suite has hubstitute generate its key; this one configures it.
    registry.add(
        "hubstitute.actions.secret-key",
        () -> java.util.Base64.getEncoder().encodeToString(new byte[32]));
  }

  /** Copies one file out of a tar stream: 512-byte headers, each followed by its file. */
  private static void extract(InputStream tar, String name, Path to) throws IOException {
    while (true) {
      byte[] header = tar.readNBytes(512);
      if (header.length < 512 || header[0] == 0) {
        throw new IllegalStateException("No " + name + " in the act archive");
      }
      String entry = new String(header, 0, 100, StandardCharsets.US_ASCII).replace("\0", "");
      long size =
          Long.parseLong(
              new String(header, 124, 12, StandardCharsets.US_ASCII).replace("\0", "").strip(), 8);
      byte[] content = tar.readNBytes((int) size);
      tar.skipNBytes((512 - size % 512) % 512);
      if (entry.equals(name)) {
        Files.write(to, content);
        return;
      }
    }
  }

  private static synchronized Path act() {
    Path directory =
        Path.of(System.getProperty("user.home"), ".cache", "hubstitute", "act-" + VERSION);
    Path binary = directory.resolve("act");
    if (Files.isExecutable(binary)) {
      return binary;
    }
    try {
      Files.createDirectories(directory);
      Path archive = Files.createTempFile(directory, "act-", ".tar.gz");
      HttpResponse<Path> response =
          HttpClient.newBuilder()
              .followRedirects(HttpClient.Redirect.NORMAL)
              .build()
              .send(
                  HttpRequest.newBuilder(URI.create(ARCHIVE)).build(),
                  HttpResponse.BodyHandlers.ofFile(archive));
      if (response.statusCode() != 200) {
        throw new IllegalStateException("Downloading " + ARCHIVE + ": " + response.statusCode());
      }
      String sha256 =
          HexFormat.of()
              .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(archive)));
      if (!sha256.equals(SHA256)) {
        throw new IllegalStateException(ARCHIVE + " has SHA-256 " + sha256 + ", not " + SHA256);
      }
      Path extracted = Files.createTempFile(directory, "act-", ".bin");
      try (InputStream in = new GZIPInputStream(Files.newInputStream(archive))) {
        extract(in, "act", extracted);
      }
      Files.setPosixFilePermissions(extracted, PosixFilePermissions.fromString("rwxr-xr-x"));
      Files.move(extracted, binary, StandardCopyOption.ATOMIC_MOVE);
      Files.delete(archive);
      return binary;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * {@code actions/{name}}, with the tree of the upstream commit, without its {@code .github},
   * (fetched once, into the user's cache) as its {@code main} and the tag's major version (e.g.
   * {@code v4}): a mirror, as a user would seed it. Mirroring another major version of a mirrored
   * action adds its tag.
   */
  protected void mirror(String name, String tag, String sha) throws Exception {
    // The organisation and its repositories are the site admin's: tests share them.
    String admin = bootstrap.login(bootstrap.admin());
    if (api().get("/orgs/actions").status() == 404) {
      Api.Response org =
          api()
              .post(
                  "/admin/organizations",
                  json("login", "actions", "admin", admin),
                  bearer(bootstrap.admin()));
      assertThat(org.status()).as(org.body()).isEqualTo(201);
    }
    String major = "refs/tags/" + tag.substring(0, tag.indexOf('.'));
    String remote = baseUrl() + "/actions/" + name + ".git";
    var credentials = LocalGit.token(bootstrap.tokenFor(admin, "repo"));
    boolean exists = api().get("/repos/actions/" + name).status() == 200;
    if (exists
        && Git.lsRemoteRepository()
            .setRemote(remote)
            .setCredentialsProvider(credentials)
            .setTags(true)
            .call()
            .stream()
            .anyMatch(ref -> ref.getName().equals(major))) {
      return;
    }
    if (!exists) {
      Api.Response created =
          api().post("/orgs/actions/repos", json("name", name), bearer(bootstrap.admin()));
      assertThat(created.status()).as(created.body()).isEqualTo(201);
    }
    Path directory =
        Path.of(
            System.getProperty("user.home"), ".cache", "hubstitute", "actions", name + "-" + sha);
    try (Git git = upstream(directory, name, tag, sha)) {
      Repository repository = git.getRepository();
      ObjectId mirrored;
      try (RevWalk walk = new RevWalk(repository);
          ObjectInserter inserter = repository.newObjectInserter()) {
        RevCommit upstream = walk.parseCommit(ObjectId.fromString(sha));
        // Without the upstream's own workflows: pushing the mirror would run them.
        org.eclipse.jgit.lib.TreeFormatter tree = new org.eclipse.jgit.lib.TreeFormatter();
        try (org.eclipse.jgit.treewalk.TreeWalk entries =
            new org.eclipse.jgit.treewalk.TreeWalk(repository)) {
          entries.addTree(upstream.getTree());
          while (entries.next()) {
            if (!entries.getNameString().equals(".github")) {
              tree.append(entries.getNameString(), entries.getFileMode(0), entries.getObjectId(0));
            }
          }
        }
        CommitBuilder commit = new CommitBuilder();
        commit.setTreeId(inserter.insert(tree));
        PersonIdent ident = new PersonIdent("Mirror", "mirror@example.com");
        commit.setAuthor(ident);
        commit.setCommitter(ident);
        commit.setMessage("Mirror of actions/" + name + "@" + tag + " (" + sha + ")\n");
        mirrored = inserter.insert(commit);
        inserter.flush();
      }
      List<RefSpec> refs = new ArrayList<>(List.of(new RefSpec(mirrored.name() + ":" + major)));
      if (!exists) {
        refs.add(new RefSpec(mirrored.name() + ":refs/heads/main"));
      }
      git.push().setRemote(remote).setCredentialsProvider(credentials).setRefSpecs(refs).call();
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
}
