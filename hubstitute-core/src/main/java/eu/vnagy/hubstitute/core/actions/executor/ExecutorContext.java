package eu.vnagy.hubstitute.core.actions.executor;

import java.nio.file.Path;
import java.util.Optional;

/** What an executor gets from hubstitute when it starts. */
public interface ExecutorContext {

  /**
   * A configuration property, e.g. {@code hubstitute.executor.act.binary}: from Spring Boot's
   * configuration (properties, environment variables, …).
   */
  Optional<String> property(String name);

  /** hubstitute's data directory, where an executor may keep what lasts between runs. */
  Path dataDirectory();
}
