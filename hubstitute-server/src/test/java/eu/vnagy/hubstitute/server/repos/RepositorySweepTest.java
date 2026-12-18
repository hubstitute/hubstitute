package eu.vnagy.hubstitute.server.repos;

import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.HubstituteApplication;
import eu.vnagy.hubstitute.server.testsupport.TestInfrastructure;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * At startup, hubstitute deletes the directories of repositories that don't exist (DESIGN.md §6),
 * and leaves everything else alone. Its own application and database, so that no other test's
 * repositories are involved.
 */
@Testcontainers
class RepositorySweepTest {

  @Container
  private static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer(TestInfrastructure.POSTGRES_IMAGE);

  @TempDir private Path dataDir;

  @Test
  void orphanedDirectoriesAreDeleted() throws Exception {
    Path repositories = Files.createDirectories(dataDir.resolve("repositories"));
    Path orphan = Files.createDirectories(repositories.resolve("4711.git/objects"));
    Path unrelated = Files.writeString(repositories.resolve("notes.txt"), "keep me");
    Path notARepository = Files.createDirectories(repositories.resolve("backup"));
    Path notADirectory = Files.writeString(repositories.resolve("4712.git"), "a file");

    try (ConfigurableApplicationContext context =
        new SpringApplicationBuilder(HubstituteApplication.class)
            .properties(
                "server.port=0",
                "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "spring.datasource.username=" + POSTGRES.getUsername(),
                "spring.datasource.password=" + POSTGRES.getPassword(),
                "hubstitute.auth.issuer-uri=http://localhost:1/unused",
                "hubstitute.data-dir=" + dataDir)
            .run()) {
      assertThat(context.isRunning()).isTrue();
    }

    assertThat(orphan.getParent()).doesNotExist();
    assertThat(unrelated).hasContent("keep me");
    assertThat(notARepository).isDirectory();
    assertThat(notADirectory).hasContent("a file");
  }
}
