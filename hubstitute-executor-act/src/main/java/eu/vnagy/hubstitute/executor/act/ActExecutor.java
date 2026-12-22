package eu.vnagy.hubstitute.executor.act;

import eu.vnagy.hubstitute.core.actions.executor.Conclusion;
import eu.vnagy.hubstitute.core.actions.executor.Executor;
import eu.vnagy.hubstitute.core.actions.executor.ExecutorContext;
import eu.vnagy.hubstitute.core.actions.executor.RunListener;
import eu.vnagy.hubstitute.core.actions.executor.RunRequest;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Runs workflows with nektos/act (DESIGN.md §8). act runs as a process next to hubstitute; it
 * starts the job containers through the container runtime's socket.
 *
 * <p>For a run, the executor clones the repository from hubstitute at the run's commit, resolves
 * the workflow's actions from hubstitute too, or from the fallback server for those it doesn't have
 * ({@link ActionResolver}), and starts act on the workflow with the event payload, the run's {@code
 * GITHUB_TOKEN} (as a secret) and the {@code GITHUB_*} URLs pointing at hubstitute. act's {@code
 * --json} output is turned into transitions and logs ({@link ActOutput}). act checks out the
 * repository itself, from the clone, for {@code actions/checkout}.
 *
 * <p>Configuration, under {@code hubstitute.executor.act.}:
 *
 * <ul>
 *   <li>{@code binary}: the act executable (default {@code act}, from the {@code PATH})
 *   <li>{@code platforms}: act's {@code -P} mappings of {@code runs-on} labels to images,
 *       comma-separated (default {@code ubuntu-latest=catthehacker/ubuntu:act-latest})
 *   <li>{@code pull}: whether act pulls images that are already there (default {@code true})
 *   <li>{@code network}: the container network jobs run in (default act's: the host's)
 *   <li>{@code docker-host}: the container runtime's socket, as {@code DOCKER_HOST} (default the
 *       environment's)
 *   <li>{@code server-url}: where jobs reach hubstitute, when that isn't its external URL
 *   <li>{@code server-host-alias}: without {@code server-url}, the host name jobs reach
 *       hubstitute's external URL by (default {@code hubstitute.localhost}; empty for its own).
 *       {@code actions/upload-artifact} v4 and its kin refuse to run against hosts other than
 *       {@code github.com}, {@code *.ghe.com} and {@code *.localhost}, which they take for GitHub
 *       Enterprise Server. git and curl resolve every {@code *.localhost} name to loopback
 *       themselves, never reading {@code /etc/hosts}, so jobs that share the executor's network
 *       (the host's network of a local container runtime, or of a Docker-in-Docker sidecar in the
 *       same pod; no service containers) reach it on loopback: at the external URL's port if
 *       hubstitute answers there, otherwise through a {@link LoopbackForwarder} to the external
 *       URL, at the same port if it can have it, else a free one. Elsewhere the alias is mapped to
 *       the external URL's host's address in {@code /etc/hosts}, which Node.js reads but git and
 *       curl don't: workflows that use git over HTTP there need {@code server-url}.
 *   <li>{@code fallback-action-url}: where actions hubstitute doesn't have come from (default
 *       {@code https://github.com}; empty for nowhere, which fails runs that use them)
 *   <li>{@code fallback-action-ttl}: how long fetched branches and tags of the fallback's actions
 *       are used before they're fetched again (default {@code PT1H}); commits are kept
 *   <li>{@code artifact-server-addr} and {@code cache-server-addr}: where act's artifact and cache
 *       servers listen, which jobs must reach (default act's: {@code 127.0.0.1} with the host's
 *       network on Linux and no service containers, the host's outbound address otherwise)
 * </ul>
 *
 * <p>act's artifact server serves {@code actions/upload-artifact} and {@code
 * actions/download-artifact} (v4 to v6); each run gets its own, on a free port, storing into the
 * run's directory, so artifacts go with the run. Jobs reach it through an {@link
 * ArtifactServerProxy}, on the artifact server's address, while act's listens on {@code 127.0.0.1}.
 * act's cache server serves {@code actions/cache}, with a directory per repository under the data
 * directory's {@code actions/cache}, so caches last between runs but aren't shared between
 * repositories.
 */
public class ActExecutor implements Executor {

  private static final Logger LOG = LoggerFactory.getLogger(ActExecutor.class);

  private static final String PREFIX = "hubstitute.executor.act.";

  private String binary;
  private List<String> platforms;
  private boolean pull;
  private String network;
  private String dockerHost;
  private String serverUrl;
  private String serverHostAlias;
  private String artifactServerAddr;
  private String cacheServerAddr;
  private Path caches;
  private FallbackActions fallback;
  private LoopbackForwarder loopback;

  private final Map<Long, Running> running = new ConcurrentHashMap<>();

  /** A run being run: its act process, once started, and whether it was cancelled. */
  private static final class Running {
    Process process;
    boolean cancelled;
  }

  @Override
  public String id() {
    return "act";
  }

  @Override
  public void initialize(ExecutorContext context) {
    binary = context.property(PREFIX + "binary").orElse("act");
    platforms =
        Arrays.stream(
                context
                    .property(PREFIX + "platforms")
                    .orElse("ubuntu-latest=catthehacker/ubuntu:act-latest")
                    .split(","))
            .map(String::strip)
            .filter(p -> !p.isEmpty())
            .toList();
    pull = Boolean.parseBoolean(context.property(PREFIX + "pull").orElse("true"));
    network = context.property(PREFIX + "network").orElse(null);
    dockerHost = context.property(PREFIX + "docker-host").orElse(null);
    serverUrl = context.property(PREFIX + "server-url").orElse(null);
    serverHostAlias =
        context.property(PREFIX + "server-host-alias").orElse("hubstitute.localhost").strip();
    artifactServerAddr = context.property(PREFIX + "artifact-server-addr").orElse(null);
    cacheServerAddr = context.property(PREFIX + "cache-server-addr").orElse(null);
    caches = context.dataDirectory().resolve("actions").resolve("cache");
    String fallbackUrl =
        context.property(PREFIX + "fallback-action-url").orElse("https://github.com").strip();
    fallback =
        fallbackUrl.isEmpty()
            ? null
            : new FallbackActions(
                fallbackUrl,
                context.dataDirectory().resolve("actions").resolve("fallback"),
                java.time.Duration.parse(
                    context.property(PREFIX + "fallback-action-ttl").orElse("PT1H")));
  }

  @Override
  public void start(RunRequest run, RunListener listener) {
    running.put(run.runId(), new Running());
    Thread.ofVirtual().name("act-run-" + run.runId()).start(() -> run(run, listener));
  }

  @Override
  public void cancel(long runId) {
    Process process = cancelled(runId);
    if (process != null) {
      Thread.ofVirtual().name("act-cancel-" + runId).start(() -> stop(process));
    }
  }

  /** Stops every run, and waits for act to have stopped their containers. */
  @Override
  public void close() {
    for (long runId : running.keySet()) {
      Process process = cancelled(runId);
      if (process != null) {
        stop(process);
      }
    }
    synchronized (this) {
      if (loopback != null) {
        try {
          loopback.close();
        } catch (IOException e) {
          LOG.debug("Couldn't close the loopback forwarder", e);
        }
      }
    }
  }

  /** Marks the run cancelled; returns its act process, if it has one yet. */
  private Process cancelled(long runId) {
    Running run = running.get(runId);
    if (run == null) {
      return null;
    }
    synchronized (run) {
      run.cancelled = true;
      return run.process;
    }
  }

  private void run(RunRequest run, RunListener listener) {
    Path directory = null;
    Conclusion conclusion = Conclusion.FAILURE;
    try {
      directory = Files.createTempDirectory("hubstitute-act-" + run.runId() + "-");
      conclusion = act(run, listener, directory);
    } catch (IOException | RuntimeException e) {
      LOG.warn("Run {} failed to run with act", run.runId(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } finally {
      Running state = running.remove(run.runId());
      if (state != null && state.cancelled) {
        conclusion = Conclusion.CANCELLED;
      }
      listener.runCompleted(conclusion);
      if (directory != null) {
        delete(directory);
      }
    }
  }

  private Conclusion act(RunRequest run, RunListener listener, Path directory)
      throws IOException, InterruptedException {
    List<String> containerOptions = new ArrayList<>();
    String base;
    String api;
    if (serverUrl != null) {
      base = serverUrl.replaceAll("/+$", "");
      api = base;
    } else if (!serverHostAlias.isEmpty() && jobsShareOurNetwork(run.workflow())) {
      // git and curl take the alias for loopback, whatever /etc/hosts says: all clients go there.
      int port = loopbackPort(run.serverUrl());
      containerOptions.add("--add-host=" + serverHostAlias + ":127.0.0.1");
      base = aliased(run.serverUrl(), port);
      api = aliased(run.apiUrl(), port);
    } else if (!serverHostAlias.isEmpty()) {
      String host = run.serverUrl().getHost();
      containerOptions.add("--add-host=" + serverHostAlias + ":" + address(host));
      base = aliased(run.serverUrl(), run.serverUrl().getPort());
      api = aliased(run.apiUrl(), run.apiUrl().getPort());
    } else {
      base = run.serverUrl().toString().replaceAll("/+$", "");
      api = run.apiUrl().toString().replaceAll("/+$", "");
    }
    CredentialsProvider credentials =
        new UsernamePasswordCredentialsProvider("x-access-token", run.token());

    Path workspace = directory.resolve("workspace");
    checkout(run, run.serverUrl().toString().replaceAll("/+$", ""), credentials, workspace);
    Path workflowFile = workspace.resolve(run.workflowPath());
    String workflow = Files.readString(workflowFile);
    String forAct = ActWorkflowCompatibility.forAct(workflow);
    if (!forAct.equals(workflow)) {
      Files.writeString(workflowFile, forAct);
    }
    ActionResolver.Resolution actions =
        new ActionResolver(
                run.serverUrl().toString().replaceAll("/+$", ""),
                credentials,
                Files.createDirectories(directory.resolve("actions")),
                fallback)
            .resolve(run.workflow(), workspace);
    if (!actions.missing().isEmpty()) {
      unresolved(run.workflow(), actions.missing(), listener);
      return Conclusion.FAILURE;
    }

    Path event = Files.writeString(directory.resolve("event.json"), run.eventPayload());
    Map<String, String> secretValues = new java.util.LinkedHashMap<>(run.secrets());
    secretValues.put("GITHUB_TOKEN", run.token());
    Path secrets = Files.writeString(directory.resolve("secrets"), dotenv(secretValues));
    Path variables = Files.writeString(directory.resolve("variables"), dotenv(run.variables()));

    int artifactPort = freePort();
    try (ArtifactServerProxy artifacts =
        new ArtifactServerProxy(artifactAddress(run.workflow()), artifactPort)) {
      List<String> command = new ArrayList<>();
      command.addAll(
          List.of(
              binary,
              run.event(),
              "--workflows",
              run.workflowPath(),
              "--eventpath",
              event.toString(),
              "--json",
              "--artifact-server-path",
              Files.createDirectories(directory.resolve("artifacts")).toString(),
              "--artifact-server-addr",
              "127.0.0.1",
              "--artifact-server-port",
              String.valueOf(artifactPort),
              "--cache-server-path",
              Files.createDirectories(caches.resolve(String.valueOf(run.repositoryId())))
                  .toString(),
              "--rm",
              "--container-daemon-socket",
              "-",
              "--pull=" + pull,
              "--secret-file",
              secrets.toString(),
              "--var-file",
              variables.toString(),
              "--actor",
              run.actor()));
      for (String platform : platforms) {
        command.addAll(List.of("--platform", platform));
      }
      if (network != null) {
        command.addAll(List.of("--network", network));
      }
      if (!containerOptions.isEmpty()) {
        command.addAll(List.of("--container-options", String.join(" ", containerOptions)));
      }
      if (cacheServerAddr != null) {
        command.addAll(List.of("--cache-server-addr", cacheServerAddr));
      }
      for (String env :
          List.of(
              "GITHUB_SERVER_URL=" + base,
              "GITHUB_API_URL=" + api,
              "GITHUB_GRAPHQL_URL=" + api + "/graphql",
              "GITHUB_REPOSITORY=" + run.repository(),
              "GITHUB_RUN_ID=" + run.runId(),
              "GITHUB_RUN_NUMBER=" + run.runNumber(),
              "GITHUB_RUN_ATTEMPT=" + run.runAttempt())) {
        command.addAll(List.of("--env", env));
      }
      run.inputs().forEach((name, value) -> command.addAll(List.of("--input", name + "=" + value)));
      actions
          .resolved()
          .forEach((action, clone) ->
              command.addAll(List.of("--local-repository", action + "=" + clone)));

      ProcessBuilder builder =
          new ProcessBuilder(command)
              .directory(workspace.toFile())
              .redirectErrorStream(true)
              .redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
      if (dockerHost != null) {
        builder.environment().put("DOCKER_HOST", dockerHost);
      }
      // act tells jobs this is its artifact server.
      builder.environment().put("ACTIONS_RUNTIME_URL", artifacts.url());
      Running state = running.get(run.runId());
      Process process;
      synchronized (state) {
        if (state.cancelled) {
          return Conclusion.CANCELLED;
        }
        process = builder.start();
        state.process = process;
      }
      ActOutput output =
          new ActOutput(
              listener, workflowName(run.workflow(), run.workflowPath()), steps(run.workflow()));
      try (BufferedReader lines =
          new BufferedReader(
              new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
        String line;
        while ((line = lines.readLine()) != null) {
          LOG.debug("act run {}: {}", run.runId(), line);
          output.line(line);
        }
      }
      int exit = process.waitFor();
      return exit == 0 && !output.failed() ? Conclusion.SUCCESS : Conclusion.FAILURE;
    }
  }

  /**
   * Where jobs reach the artifact server: the configured address, or the one act would pick for
   * itself: loopback if the jobs share the host's network (Linux, the host's network, no service
   * containers, which get a network of their own), the host's outbound address otherwise.
   */
  private String artifactAddress(String workflow) {
    if (artifactServerAddr != null) {
      return artifactServerAddr;
    }
    if (onTheHostNetwork(workflow)) {
      return "127.0.0.1";
    }
    try (DatagramSocket socket = new DatagramSocket()) {
      // Connecting a UDP socket sends nothing; it picks the interface to route by.
      socket.connect(InetAddress.getByName("8.8.8.8"), 80);
      InetAddress local = socket.getLocalAddress();
      return local.isAnyLocalAddress() ? "127.0.0.1" : local.getHostAddress();
    } catch (IOException e) {
      return "127.0.0.1";
    }
  }

  /**
   * Each job's steps, by the job's key: their {@code id}s and names. An unnamed step is named as
   * act names it: by what it uses, or its script.
   */
  private static Map<String, List<ActOutput.Step>> steps(String workflow) {
    Map<String, List<ActOutput.Step>> steps = new java.util.HashMap<>();
    try {
      // act refuses a workflow that isn't a mapping with a mapping of jobs, or has a step that
      // isn't a mapping; the casts fail only for those.
      Map<?, ?> root =
          (Map<?, ?>) new Yaml(new SafeConstructor(new LoaderOptions())).load(workflow);
      Map<?, ?> jobs = (Map<?, ?>) root.get("jobs");
      jobs.forEach((key, job) -> {
        // A job that calls a reusable workflow has no steps.
        if (((Map<?, ?>) job).get("steps") instanceof List<?> list) {
          steps.put(
              String.valueOf(key),
              list.stream()
                  .map(step -> (Map<?, ?>) step)
                  .map(step ->
                      new ActOutput.Step(
                          step.get("id") == null ? null : String.valueOf(step.get("id")),
                          stepName(step)))
                  .toList());
        }
      });
    } catch (RuntimeException e) {
      // Not a workflow act runs: it reports the steps by their place, if at all.
    }
    return steps;
  }

  private static String stepName(Map<?, ?> step) {
    for (String field : List.of("name", "uses", "run")) {
      if (step.get(field) != null) {
        return String.valueOf(step.get(field)).strip();
      }
    }
    return "";
  }

  /**
   * Fails every job of the run in its set-up, as GitHub does when it can't resolve an action,
   * naming the actions that are nowhere.
   */
  private void unresolved(String workflow, List<String> missing, RunListener listener) {
    String where = fallback == null ? "on hubstitute" : "on hubstitute or " + fallback.url();
    StringBuilder log = new StringBuilder();
    for (String action : missing) {
      log.append(java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
          .append(" Error: Unable to resolve action ")
          .append(action)
          .append(": it is not ")
          .append(where)
          .append('\n');
    }
    listener.runStarted();
    Map<?, ?> jobs =
        (Map<?, ?>)
            ((Map<?, ?>) new Yaml(new SafeConstructor(new LoaderOptions())).load(workflow))
                .get("jobs");
    jobs.forEach((key, job) -> {
      String name = String.valueOf(Objects.requireNonNullElse(((Map<?, ?>) job).get("name"), key));
      listener.jobStarted(String.valueOf(key), name);
      listener.stepStarted(String.valueOf(key), 1, "Set up job");
      listener.log(String.valueOf(key), log.toString());
      listener.stepCompleted(String.valueOf(key), 1, Conclusion.FAILURE);
      listener.jobCompleted(String.valueOf(key), Conclusion.FAILURE);
    });
  }

  /**
   * Whether the jobs run on the host's network: on Linux, with the host's network, and without
   * service containers, which get a network of their own.
   */
  private boolean onTheHostNetwork(String workflow) {
    boolean linux = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("linux");
    return linux && (network == null || network.equals("host")) && !hasServices(workflow);
  }

  /**
   * Whether the jobs share the executor's network, so that their loopback is its: they run on the
   * host's network of a container runtime on this host (a local socket, or a loopback address, as a
   * Docker-in-Docker sidecar in the same pod).
   */
  private boolean jobsShareOurNetwork(String workflow) {
    if (!onTheHostNetwork(workflow)) {
      return false;
    }
    String daemon = dockerHost != null ? dockerHost : System.getenv("DOCKER_HOST");
    if (daemon == null || daemon.isBlank() || daemon.startsWith("unix://")) {
      return true;
    }
    try {
      String host = URI.create(daemon).getHost();
      return host != null && InetAddress.getByName(host).isLoopbackAddress();
    } catch (IllegalArgumentException | java.net.UnknownHostException e) {
      return false;
    }
  }

  /**
   * The port jobs reach hubstitute at on loopback: the external URL's, if hubstitute already
   * listens there (its external URL is its own port, or a service's of the same number), otherwise
   * a {@link LoopbackForwarder}'s to the external URL, on the same port if it can have it.
   */
  private synchronized int loopbackPort(URI server) throws IOException {
    if (loopback != null) {
      return loopback.port();
    }
    int port = server.getPort() >= 0 ? server.getPort() : defaultPort(server);
    if (servesHubstitute(port)) {
      return port;
    }
    loopback = LoopbackForwarder.open(port, server.getHost(), port);
    LOG.info(
        "Jobs reach {} at 127.0.0.1:{}, forwarded to {}:{}",
        serverHostAlias,
        loopback.port(),
        server.getHost(),
        port);
    return loopback.port();
  }

  /** Whether hubstitute answers on the loopback port. */
  private static boolean servesHubstitute(int port) {
    try (java.net.http.HttpClient client =
        java.net.http.HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(2))
            .build()) {
      java.net.http.HttpResponse<Void> response =
          client.send(
              java.net.http.HttpRequest.newBuilder(
                      URI.create("http://127.0.0.1:" + port + "/_hubstitute/health/liveness"))
                  .timeout(java.time.Duration.ofSeconds(5))
                  .build(),
              java.net.http.HttpResponse.BodyHandlers.discarding());
      return response.statusCode() == 200;
    } catch (IOException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  /** Whether a job of the workflow has service containers. */
  private static boolean hasServices(String workflow) {
    try {
      Object document = new Yaml(new SafeConstructor(new LoaderOptions())).load(workflow);
      return document instanceof Map<?, ?> root
          && root.get("jobs") instanceof Map<?, ?> jobs
          && jobs.values().stream()
              .anyMatch(job ->
                  job instanceof Map<?, ?> map
                      && map.get("services") instanceof Map<?, ?> services
                      && !services.isEmpty());
    } catch (RuntimeException e) {
      return false;
    }
  }

  /** The host's address, IPv4 if it has one: {@code --add-host} takes it after a colon. */
  private static String address(String host) throws java.net.UnknownHostException {
    InetAddress[] addresses = InetAddress.getAllByName(host);
    for (InetAddress address : addresses) {
      if (address instanceof java.net.Inet4Address) {
        return address.getHostAddress();
      }
    }
    return "[" + addresses[0].getHostAddress() + "]";
  }

  private static int defaultPort(URI url) {
    return "https".equalsIgnoreCase(url.getScheme()) ? 443 : 80;
  }

  /** The URL, with the alias for its host, and the port (left out if it's the scheme's). */
  private String aliased(URI url, int port) {
    try {
      return new URI(
              url.getScheme(),
              url.getUserInfo(),
              serverHostAlias,
              port == defaultPort(url) ? -1 : port,
              url.getPath(),
              null,
              null)
          .toString()
          .replaceAll("/+$", "");
    } catch (java.net.URISyntaxException e) {
      throw new IllegalArgumentException(e);
    }
  }

  /** A port nothing listens on now, for a run's artifact server. */
  private static int freePort() throws IOException {
    try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }

  /** The repository at the run's commit, on a branch named as the run's, as act wants it. */
  private static void checkout(
      RunRequest run, String gitBase, CredentialsProvider credentials, Path workspace)
      throws IOException {
    try (Git git =
        Git.cloneRepository()
            .setURI(gitBase + "/" + run.repository() + ".git")
            .setDirectory(workspace.toFile())
            .setCredentialsProvider(credentials)
            .setNoCheckout(true)
            .call()) {
      // A pull request's merge commit is under refs/pull, which clones don't fetch.
      if (!run.ref().startsWith(Constants.R_HEADS) && !run.ref().startsWith(Constants.R_TAGS)) {
        git.fetch()
            .setCredentialsProvider(credentials)
            .setRefSpecs(new org.eclipse.jgit.transport.RefSpec(run.ref() + ":" + run.ref()))
            .call();
      }
      // The clone made the default branch: move it, or the run's branch, to the run's commit.
      git.checkout().setName(run.sha()).call();
      if (run.ref().startsWith(Constants.R_HEADS)) {
        String branch = run.ref().substring(Constants.R_HEADS.length());
        git.branchCreate().setName(branch).setStartPoint(run.sha()).setForce(true).call();
        git.checkout().setName(branch).call();
      }
    } catch (org.eclipse.jgit.api.errors.GitAPIException e) {
      throw new IOException("Can't check out " + run.repository() + " at " + run.sha(), e);
    }
  }

  /**
   * Values as act reads its secret and variable files (dotenv): single-quoted, which keeps them as
   * they are, unless they hold a single quote; then double-quoted, with escapes, and {@code $}
   * escaped so that it isn't expanded.
   */
  static String dotenv(Map<String, String> values) {
    StringBuilder file = new StringBuilder();
    values.forEach((name, value) -> {
      file.append(name).append('=');
      if (value.indexOf('\'') < 0) {
        file.append('\'').append(value).append('\'');
      } else {
        file.append('"')
            .append(
                value
                    .replace("\\", "\\\\")
                    .replace("\"", "\\\"")
                    .replace("\n", "\\n")
                    .replace("\r", "\\r")
                    .replace("$", "\\$"))
            .append('"');
      }
      file.append('\n');
    });
    return file.toString();
  }

  /** The workflow's name, as act prefixes job names with it. */
  private static String workflowName(String workflow, String path) {
    try {
      Object document = new Yaml(new SafeConstructor(new LoaderOptions())).load(workflow);
      if (document instanceof Map<?, ?> map && map.get("name") instanceof String name) {
        return name;
      }
    } catch (RuntimeException e) {
      // act fails on it too, and reports it.
    }
    return path;
  }

  /**
   * Stops act with {@code SIGTERM}, upon which it stops and removes its containers; forcibly if it
   * takes too long. Through the process handle: {@link Process#destroy()} would also close act's
   * output, which is still being read, and act would die writing to it, leaving its containers.
   */
  private static void stop(Process process) {
    ProcessHandle handle = process.toHandle();
    handle.destroy();
    try {
      if (!process.waitFor(60, TimeUnit.SECONDS)) {
        handle.destroyForcibly();
      }
    } catch (InterruptedException e) {
      handle.destroyForcibly();
      Thread.currentThread().interrupt();
    }
  }

  private static void delete(Path directory) {
    try (Stream<Path> files = Files.walk(directory)) {
      files.sorted(Comparator.reverseOrder()).forEach(ActExecutor::deleteQuietly);
    } catch (IOException | UncheckedIOException e) {
      LOG.debug("Couldn't delete {}", directory, e);
    }
  }

  private static void deleteQuietly(Path file) {
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
