package eu.vnagy.hubstitute.executor.act;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;

/**
 * What of a workflow act refuses but GitHub runs, taken out before act reads it (DESIGN.md §8):
 * {@code concurrency.queue}, at the workflow's and the jobs' level. act 0.2.99 validates workflows
 * against a schema without it, and fails the run before any job. hubstitute doesn't queue runs by
 * concurrency group anyway.
 *
 * <p>The workflow's text is kept as it is but for the lines of what's taken out: parsing and
 * writing it again would change it (e.g. {@code on} is {@code true} in YAML 1.1). Only block
 * mappings are changed; a flow one ({@code {group: g, queue: max}}) is left as it is.
 *
 * <p>TODO: remove once act accepts {@code concurrency.queue} in a release (nektos/act#6095, fix
 * proposed in nektos/act#6096), and pin that release.
 */
final class ActWorkflowCompatibility {

  private ActWorkflowCompatibility() {}

  /** The workflow, without what act refuses; the same text if there's nothing to take out. */
  static String forAct(String workflow) {
    Node root;
    try {
      root = new Yaml(new SafeConstructor(new LoaderOptions())).compose(new StringReader(workflow));
    } catch (RuntimeException notYaml) {
      return workflow;
    }
    if (!(root instanceof MappingNode document)) {
      return workflow;
    }
    String[] lines = workflow.split("(?<=\n)", -1);
    TreeSet<Integer> removed = new TreeSet<>();
    queue(document, lines, removed);
    if (value(document, "jobs") instanceof MappingNode jobs) {
      for (NodeTuple job : jobs.getValue()) {
        if (job.getValueNode() instanceof MappingNode mapping) {
          queue(mapping, lines, removed);
        }
      }
    }
    if (removed.isEmpty()) {
      return workflow;
    }
    StringBuilder kept = new StringBuilder(workflow.length());
    for (int line = 0; line < lines.length; line++) {
      if (!removed.contains(line)) {
        kept.append(lines[line]);
      }
    }
    return kept.toString();
  }

  /** Marks the lines of {@code owner}'s {@code concurrency.queue}, if it has one, as removed. */
  private static void queue(MappingNode owner, String[] lines, TreeSet<Integer> removed) {
    NodeTuple concurrency = tuple(owner, "concurrency");
    if (concurrency == null
        || !(concurrency.getValueNode() instanceof MappingNode mapping)
        || mapping.getFlowStyle() == DumperOptions.FlowStyle.FLOW) {
      return;
    }
    NodeTuple queue = tuple(mapping, "queue");
    if (queue == null) {
      return;
    }
    // Without anything else in it, the whole concurrency entry goes.
    removed.addAll(lines(mapping.getValue().size() == 1 ? concurrency : queue, lines));
  }

  /** The lines a block mapping's entry takes, from its key's to its value's last. */
  private static List<Integer> lines(NodeTuple entry, String[] text) {
    int first = entry.getKeyNode().getStartMark().getLine();
    Mark end = entry.getValueNode().getEndMark();
    int last = end.getLine();
    // A block value ends where the next entry starts: on the line before, if only the next
    // entry's indentation comes before its end (a scalar ends after itself, on its key's line).
    if (text[last].substring(0, Math.min(end.getColumn(), text[last].length())).isBlank()) {
      last--;
    }
    List<Integer> lines = new ArrayList<>();
    for (int line = first; line <= last; line++) {
      lines.add(line);
    }
    return lines;
  }

  private static NodeTuple tuple(MappingNode mapping, String key) {
    for (NodeTuple tuple : mapping.getValue()) {
      if (tuple.getKeyNode() instanceof ScalarNode scalar && scalar.getValue().equals(key)) {
        return tuple;
      }
    }
    return null;
  }

  private static Node value(MappingNode mapping, String key) {
    NodeTuple tuple = tuple(mapping, key);
    return tuple == null ? null : tuple.getValueNode();
  }
}
