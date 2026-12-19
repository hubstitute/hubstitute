package eu.vnagy.hubstitute.core.actions.executor;

import java.util.Optional;

/** What an executor gets from hubstitute when it starts. */
public interface ExecutorContext {

  /**
   * A configuration property, e.g. {@code hubstitute.executor.act.binary}: from Spring Boot's
   * configuration (properties, environment variables, …).
   */
  Optional<String> property(String name);
}
