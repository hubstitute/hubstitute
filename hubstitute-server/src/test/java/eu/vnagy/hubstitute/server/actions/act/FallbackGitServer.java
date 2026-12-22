package eu.vnagy.hubstitute.server.actions.act;

import com.sun.net.httpserver.Filter;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.SimpleFileServer;
import eu.vnagy.hubstitute.server.testsupport.LocalGit;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.CredentialsProvider;

/**
 * The executor-act suite's stand-in for github.com, where actions hubstitute doesn't have come
 * from: a real git server over HTTP, git's "dumb" protocol (plain files: {@code info/refs}, the
 * objects and packs), served from a directory by the JDK's file server. It counts the requests it
 * gets, to tell whether the executor fetched again.
 */
final class FallbackGitServer {

  private static FallbackGitServer instance;

  private final Path root;
  private final HttpServer server;
  private final AtomicInteger requests = new AtomicInteger();

  private FallbackGitServer() throws IOException {
    root = Files.createTempDirectory("hubstitute-fallback-git-").toAbsolutePath();
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server
        .createContext("/", SimpleFileServer.createFileHandler(root))
        .getFilters()
        .add(
            new Filter() {
              @Override
              public void doFilter(HttpExchange exchange, Chain chain) throws IOException {
                requests.incrementAndGet();
                chain.doFilter(exchange);
              }

              @Override
              public String description() {
                return "counts requests";
              }
            });
    server.start();
  }

  static synchronized FallbackGitServer instance() {
    if (instance == null) {
      try {
        instance = new FallbackGitServer();
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    return instance;
  }

  String url() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  int requests() {
    return requests.get();
  }

  /**
   * Commits {@code action.yml} to {@code owner/repo}'s {@code main} (creating the repository), tags
   * the commit with {@code tags}, and returns the commit's SHA.
   */
  String commit(String repository, String actionYml, String... tags) throws Exception {
    Path bare = root.resolve(repository + ".git");
    if (!Files.isDirectory(bare)) {
      Git.init().setBare(true).setInitialBranch("main").setDirectory(bare.toFile()).call().close();
    }
    String remote = bare.toUri().toString();
    String sha;
    try (LocalGit local = LocalGit.init()) {
      if (Files.exists(bare.resolve("refs/heads/main"))) {
        local
            .git()
            .fetch()
            .setRemote(remote)
            .setRefSpecs("+refs/heads/main:refs/heads/main")
            .call();
        local.git().reset().setMode(org.eclipse.jgit.api.ResetCommand.ResetType.HARD).call();
      }
      sha = local.commit("action.yml", actionYml, "Action");
      String[] refSpecs = new String[tags.length + 1];
      refSpecs[0] = "refs/heads/main:refs/heads/main";
      for (int i = 0; i < tags.length; i++) {
        local.lightweightTag(tags[i]);
        refSpecs[i + 1] = "refs/tags/" + tags[i] + ":refs/tags/" + tags[i];
      }
      local.push(remote, CredentialsProvider.getDefault(), refSpecs);
    }
    serverInfo(bare);
    return sha;
  }

  /** What {@code git update-server-info} writes, for the dumb protocol: the refs and the packs. */
  private static void serverInfo(Path bare) throws IOException {
    try (Git git = Git.open(bare.toFile())) {
      Repository repository = git.getRepository();
      StringBuilder refs = new StringBuilder();
      for (Ref ref : repository.getRefDatabase().getRefs()) {
        refs.append(ref.getObjectId().name()).append('\t').append(ref.getName()).append('\n');
      }
      Files.createDirectories(bare.resolve("info"));
      Files.writeString(bare.resolve("info/refs"), refs, StandardCharsets.UTF_8);
    }
    Path packs = bare.resolve("objects/pack");
    String list = "";
    if (Files.isDirectory(packs)) {
      try (Stream<Path> files = Files.list(packs)) {
        list =
            files
                .map(file -> file.getFileName().toString())
                .filter(name -> name.endsWith(".pack"))
                .map(name -> "P " + name + "\n")
                .collect(Collectors.joining());
      }
    }
    Files.createDirectories(bare.resolve("objects/info"));
    Files.writeString(bare.resolve("objects/info/packs"), list + "\n", StandardCharsets.UTF_8);
  }
}
