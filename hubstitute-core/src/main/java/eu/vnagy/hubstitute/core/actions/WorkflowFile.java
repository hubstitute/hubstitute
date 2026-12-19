package eu.vnagy.hubstitute.core.actions;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * What hubstitute reads from a workflow file: its name, and whether and with which inputs it can be
 * dispatched. Running it is the executor's business.
 *
 * @param name the workflow's {@code name}, or its path if it has none (as on GitHub)
 * @param dispatchable whether {@code on} has {@code workflow_dispatch}
 * @param inputs {@code workflow_dispatch}'s inputs, in file order
 */
public record WorkflowFile(String name, boolean dispatchable, Map<String, Input> inputs) {

  private static final String DISPATCH = "workflow_dispatch";

  /** A {@code workflow_dispatch} input. */
  public record Input(boolean required, String defaultValue) {}

  /** Reads a workflow file; one that isn't valid YAML has only a name, its path. */
  public static WorkflowFile parse(String path, String content) {
    Object document;
    try {
      document = new Yaml(new SafeConstructor(new LoaderOptions())).load(content);
    } catch (YAMLException e) {
      return new WorkflowFile(path, false, Map.of());
    }
    if (!(document instanceof Map<?, ?> workflow)) {
      return new WorkflowFile(path, false, Map.of());
    }
    String name = workflow.get("name") instanceof String n && !n.isBlank() ? n : path;
    // YAML 1.1 reads a bare "on" as true.
    Object on = workflow.containsKey("on") ? workflow.get("on") : workflow.get(Boolean.TRUE);
    boolean dispatchable =
        switch (on) {
          case String event -> event.equals(DISPATCH);
          case List<?> events -> events.contains(DISPATCH);
          case Map<?, ?> events -> events.containsKey(DISPATCH);
          case null, default -> false;
        };
    Map<String, Input> inputs = new LinkedHashMap<>();
    if (on instanceof Map<?, ?> events
        && events.get(DISPATCH) instanceof Map<?, ?> dispatch
        && dispatch.get("inputs") instanceof Map<?, ?> declared) {
      declared.forEach((key, value) -> {
        Map<?, ?> input = value instanceof Map<?, ?> m ? m : Map.of();
        Object defaultValue = input.get("default");
        inputs.put(
            String.valueOf(key),
            new Input(
                Boolean.TRUE.equals(input.get("required")),
                defaultValue == null ? null : String.valueOf(defaultValue)));
      });
    }
    return new WorkflowFile(name, dispatchable, inputs);
  }
}
