package eu.vnagy.hubstitute.core.actions;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * What hubstitute reads from a workflow file: its name, the events that trigger it, and with which
 * inputs it can be dispatched. Running it is the executor's business.
 *
 * @param name the workflow's {@code name}, or its path if it has none (as on GitHub)
 * @param runName its {@code run-name}, unevaluated; {@code null} without one
 * @param on the events in {@code on}, each with its configuration ({@code types}, filters, …): an
 *     empty map where the event is named without one (the string and list forms of {@code on})
 * @param inputs {@code workflow_dispatch}'s inputs, in file order
 */
public record WorkflowFile(
    String name, String runName, Map<String, Map<?, ?>> on, Map<String, Input> inputs) {

  static final String DISPATCH = "workflow_dispatch";

  /** A {@code workflow_dispatch} input. */
  public record Input(boolean required, String defaultValue) {}

  /** Whether {@code on} has {@code workflow_dispatch}. */
  public boolean dispatchable() {
    return on.containsKey(DISPATCH);
  }

  /**
   * Whether an event of this activity type triggers the workflow: the event is in {@code on}, and
   * its {@code types} have the type, or, without {@code types}, the event's default types do
   * ({@code null} for every type).
   */
  public boolean triggeredBy(String event, String type, Collection<String> defaultTypes) {
    Map<?, ?> config = on.get(event);
    if (config == null) {
      return false;
    }
    return switch (config.get("types")) {
      case String one -> one.equals(type);
      case List<?> types -> types.contains(type);
      case null, default -> defaultTypes == null || defaultTypes.contains(type);
    };
  }

  /** Reads a workflow file; one that isn't valid YAML has only a name, its path. */
  public static WorkflowFile parse(String path, String content) {
    Object document;
    try {
      document = new Yaml(new SafeConstructor(new LoaderOptions())).load(content);
    } catch (YAMLException e) {
      return new WorkflowFile(path, null, Map.of(), Map.of());
    }
    if (!(document instanceof Map<?, ?> workflow)) {
      return new WorkflowFile(path, null, Map.of(), Map.of());
    }
    String name = workflow.get("name") instanceof String n && !n.isBlank() ? n : path;
    // YAML 1.1 reads a bare "on" as true.
    Object declared = workflow.containsKey("on") ? workflow.get("on") : workflow.get(Boolean.TRUE);
    Map<String, Map<?, ?>> on = new LinkedHashMap<>();
    switch (declared) {
      case String event -> on.put(event, Map.of());
      case List<?> events -> events.forEach(event -> on.put(String.valueOf(event), Map.of()));
      case Map<?, ?> events ->
          events.forEach((event, config) ->
              on.put(String.valueOf(event), config instanceof Map<?, ?> m ? m : Map.of()));
      case null, default -> {
        // No triggers.
      }
    }
    Map<String, Input> inputs = new LinkedHashMap<>();
    if (on.getOrDefault(DISPATCH, Map.of()).get("inputs") instanceof Map<?, ?> given) {
      given.forEach((key, value) -> {
        Map<?, ?> input = value instanceof Map<?, ?> m ? m : Map.of();
        Object defaultValue = input.get("default");
        inputs.put(
            String.valueOf(key),
            new Input(
                Boolean.TRUE.equals(input.get("required")),
                defaultValue == null ? null : String.valueOf(defaultValue)));
      });
    }
    String runName = workflow.get("run-name") instanceof String r && !r.isBlank() ? r : null;
    return new WorkflowFile(name, runName, on, inputs);
  }
}
