package eu.vnagy.hubstitute.server;

import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.SpecConformance;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Every implemented operation ({@code openapi/operations.txt}) is exercised by at least one test
 * that got a successful response (DESIGN.md §4).
 *
 * <p>The Surefire suites record exercised operations into files; this test runs afterwards, in
 * Failsafe. When running only some tests, skip it with {@code -DskipITs}.
 */
class OperationCoverageIT {

  @Test
  void everyImplementedOperationIsExercised() throws IOException {
    Path file = Path.of(System.getProperty(SpecConformance.EXERCISED_FILE_PROPERTY));
    assertThat(file).as("written by the Surefire suite").exists();
    // Each Surefire suite (the main one, executor-act's) writes its own file next to it.
    Set<String> exercised = new TreeSet<>();
    try (Stream<Path> files = Files.list(file.getParent())) {
      for (Path suite :
          files
              .filter(f -> f.getFileName().toString().startsWith("exercised-operations"))
              .toList()) {
        exercised.addAll(Files.readAllLines(suite));
      }
    }

    Set<String> implemented = new TreeSet<>();
    SpecConformance.operations().forEach(op -> implemented.add(op.operationId()));

    assertThat(implemented).isNotEmpty();
    assertThat(exercised)
        .as("operations with a successful response in a test")
        .containsAll(implemented);
  }
}
