package eu.vnagy.hubstitute.core.actions;

import eu.vnagy.hubstitute.core.actions.executor.Executor;
import eu.vnagy.hubstitute.core.actions.executor.ExecutorContext;
import eu.vnagy.hubstitute.core.config.HubstituteProperties;
import jakarta.annotation.PreDestroy;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * The workflow executor, found with {@link ServiceLoader} (DESIGN.md §8): exactly one is used for
 * every run; with none, runs stay {@code queued}; with more than one, hubstitute doesn't start.
 */
@Component
public class ExecutorRegistry {

  private static final Logger LOG = LoggerFactory.getLogger(ExecutorRegistry.class);

  private final Optional<Executor> executor;

  public ExecutorRegistry(Environment environment, HubstituteProperties properties) {
    List<Executor> found =
        ServiceLoader.load(Executor.class, ExecutorRegistry.class.getClassLoader()).stream()
            .map(ServiceLoader.Provider::get)
            .toList();
    if (found.size() > 1) {
      throw new IllegalStateException(
          "More than one workflow executor is on the classpath ("
              + found.stream().map(Executor::id).collect(Collectors.joining(", "))
              + "); hubstitute uses exactly one. Remove all but one of their jars.");
    }
    executor = found.stream().findFirst();
    executor.ifPresentOrElse(
        e -> {
          e.initialize(
              new ExecutorContext() {
                @Override
                public Optional<String> property(String name) {
                  return Optional.ofNullable(environment.getProperty(name));
                }

                @Override
                public Path dataDirectory() {
                  return properties.dataDir();
                }
              });
          LOG.info("Workflow runs go to the {} executor", e.id());
        },
        () -> LOG.info("No workflow executor on the classpath: workflow runs stay queued"));
  }

  public Optional<Executor> executor() {
    return executor;
  }

  @PreDestroy
  void close() {
    executor.ifPresent(Executor::close);
  }
}
