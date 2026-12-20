package eu.vnagy.hubstitute.server.testsupport;

import java.nio.file.Path;
import org.testcontainers.images.builder.ImageFromDockerfile;

/** hubstitute's Docker image, built from the Dockerfile and the packaged jar, as a user would. */
public final class ServerImage {

  private static final Path JAR = Path.of(System.getProperty("hubstitute.server.jar"));
  private static final Path EXECUTORS = Path.of(System.getProperty("hubstitute.server.executors"));
  private static final Path DOCKERFILE =
      Path.of(System.getProperty("hubstitute.server.dockerfile"));

  private ServerImage() {}

  public static ImageFromDockerfile build() {
    return new ImageFromDockerfile("hubstitute-server-it", false)
        .withFileFromPath("Dockerfile", DOCKERFILE)
        .withFileFromPath("target/" + JAR.getFileName(), JAR)
        .withFileFromPath("target/executors", EXECUTORS);
  }
}
