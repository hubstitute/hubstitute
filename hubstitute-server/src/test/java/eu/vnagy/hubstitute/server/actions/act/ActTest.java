package eu.vnagy.hubstitute.server.actions.act;

import eu.vnagy.hubstitute.server.actions.ActionsTestSupport;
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
import java.util.HexFormat;
import java.util.zip.GZIPInputStream;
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
 * ~/.cache/hubstitute}; the job image is pulled once, so runs need no network.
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
    registry.add("hubstitute.executor.act.docker-host", () -> dockerHost);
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
}
