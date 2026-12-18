package eu.vnagy.hubstitute.openapi.trimmer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Trims an OpenAPI 3 description down to a list of operations, plus every component they reference,
 * directly or transitively.
 *
 * <p>The full GitHub description has around 850 paths. hubstitute generates code from, and
 * validates responses against, only the operations it implements. See DESIGN.md §4.
 *
 * <p>Usage: {@code OpenApiTrimmer <spec.json> <operations.txt> <output.json>}. The operations file
 * holds one {@code operationId} per line. Blank lines and lines starting with {@code #} are
 * ignored.
 *
 * <p>The tool fails, instead of producing a partial description, when a listed operation doesn't
 * exist, when the list has duplicates, or when a reference can't be resolved.
 */
public final class OpenApiTrimmer {

  private static final Set<String> HTTP_METHODS =
      Set.of("get", "put", "post", "delete", "options", "head", "patch", "trace");

  private static final String COMPONENTS_PREFIX = "#/components/";

  private static final ObjectMapper MAPPER = JsonMapper.builder().build();

  private OpenApiTrimmer() {}

  public static void main(String[] args) throws IOException {
    if (args.length != 3) {
      throw new IllegalArgumentException(
          "Usage: OpenApiTrimmer <spec.json> <operations.txt> <output.json>");
    }
    Path specFile = Path.of(args[0]);
    Path operationsFile = Path.of(args[1]);
    Path outputFile = Path.of(args[2]);

    ObjectNode spec = (ObjectNode) MAPPER.readTree(specFile.toFile());
    Set<String> operationIds = readOperationIds(operationsFile);
    ObjectNode trimmed = trim(spec, operationIds);

    Path parent = outputFile.toAbsolutePath().getParent();
    Files.createDirectories(parent);
    MAPPER.writerWithDefaultPrettyPrinter().writeValue(outputFile.toFile(), trimmed);
  }

  private static Set<String> readOperationIds(Path operationsFile) throws IOException {
    Set<String> operationIds = new LinkedHashSet<>();
    List<String> lines = Files.readAllLines(operationsFile);
    for (String rawLine : lines) {
      String line = rawLine.strip();
      if (line.isEmpty() || line.startsWith("#")) {
        continue;
      }
      if (!operationIds.add(line)) {
        throw new IllegalArgumentException(
            "Duplicate operationId in " + operationsFile + ": " + line);
      }
    }
    return operationIds;
  }

  private static ObjectNode trim(ObjectNode spec, Set<String> operationIds) {
    ObjectNode paths = trimPaths(spec, operationIds);
    ObjectNode result = spec.deepCopy();
    result.remove("x-webhooks");
    result.set("paths", paths);
    result.set("components", trimComponents(spec, paths));
    if (spec.has("tags")) {
      result.set("tags", trimTags(spec, paths));
    }
    return result;
  }

  private static ObjectNode trimPaths(ObjectNode spec, Set<String> operationIds) {
    ObjectNode paths = MAPPER.createObjectNode();
    Set<String> found = new HashSet<>();
    for (Map.Entry<String, JsonNode> path : spec.path("paths").properties()) {
      ObjectNode keptItem = MAPPER.createObjectNode();
      boolean keepPath = false;
      for (Map.Entry<String, JsonNode> field : path.getValue().properties()) {
        if (!HTTP_METHODS.contains(field.getKey())) {
          // Path-level fields (parameters, summary, servers) apply to every kept operation.
          keptItem.set(field.getKey(), field.getValue());
          continue;
        }
        String operationId = field.getValue().path("operationId").asString();
        if (operationIds.contains(operationId)) {
          keptItem.set(field.getKey(), field.getValue());
          found.add(operationId);
          keepPath = true;
        }
      }
      if (keepPath) {
        paths.set(path.getKey(), keptItem);
      }
    }

    Set<String> missing = new TreeSet<>(operationIds);
    missing.removeAll(found);
    if (!missing.isEmpty()) {
      throw new IllegalArgumentException("Unknown operationIds: " + missing);
    }
    return paths;
  }

  /** Keeps the components reachable from the kept paths, in their original order. */
  private static ObjectNode trimComponents(ObjectNode spec, ObjectNode paths) {
    JsonNode components = spec.path("components");
    Map<String, Set<String>> used = new HashMap<>();
    Deque<JsonNode> pending = new ArrayDeque<>();
    pending.push(paths);
    while (!pending.isEmpty()) {
      for (String ref : collectRefs(pending.pop())) {
        String[] typeAndName = parseComponentRef(ref);
        String type = typeAndName[0];
        String name = typeAndName[1];
        JsonNode component = components.path(type).path(name);
        if (component.isMissingNode()) {
          throw new IllegalArgumentException("Unresolvable reference: " + ref);
        }
        if (used.computeIfAbsent(type, _ -> new HashSet<>()).add(name)) {
          pending.push(component);
        }
      }
    }

    ObjectNode result = MAPPER.createObjectNode();
    for (Map.Entry<String, JsonNode> type : components.properties()) {
      Set<String> usedNames = used.getOrDefault(type.getKey(), Set.of());
      ObjectNode kept = MAPPER.createObjectNode();
      for (Map.Entry<String, JsonNode> component : type.getValue().properties()) {
        if (usedNames.contains(component.getKey())) {
          kept.set(component.getKey(), component.getValue());
        }
      }
      if (!kept.isEmpty()) {
        result.set(type.getKey(), kept);
      }
    }
    return result;
  }

  /** Every {@code $ref} and discriminator mapping target inside the node. */
  private static Set<String> collectRefs(JsonNode root) {
    Set<String> refs = new LinkedHashSet<>();
    Deque<JsonNode> pending = new ArrayDeque<>();
    pending.push(root);
    while (!pending.isEmpty()) {
      JsonNode node = pending.pop();
      if (node.isObject()) {
        for (Map.Entry<String, JsonNode> field : node.properties()) {
          if (field.getKey().equals("$ref") && field.getValue().isString()) {
            refs.add(field.getValue().asString());
          } else if (field.getKey().equals("discriminator")) {
            for (JsonNode target : field.getValue().path("mapping")) {
              refs.add(target.asString());
            }
          } else {
            pending.push(field.getValue());
          }
        }
      } else if (node.isArray()) {
        node.forEach(pending::push);
      }
    }
    return refs;
  }

  /** Splits {@code #/components/<type>/<name>} into type and (JSON Pointer-decoded) name. */
  private static String[] parseComponentRef(String ref) {
    if (!ref.startsWith(COMPONENTS_PREFIX)) {
      throw new IllegalArgumentException("Unsupported reference: " + ref);
    }
    String[] parts = ref.substring(COMPONENTS_PREFIX.length()).split("/", -1);
    if (parts.length != 2) {
      throw new IllegalArgumentException("Unsupported reference: " + ref);
    }
    return new String[] {decodePointerToken(parts[0]), decodePointerToken(parts[1])};
  }

  private static String decodePointerToken(String token) {
    return token.replace("~1", "/").replace("~0", "~");
  }

  /** Keeps the tags used by the kept operations, in their original order. */
  private static JsonNode trimTags(ObjectNode spec, ObjectNode paths) {
    Set<String> usedTags = new HashSet<>();
    for (JsonNode pathItem : paths) {
      for (Map.Entry<String, JsonNode> field : pathItem.properties()) {
        if (HTTP_METHODS.contains(field.getKey())) {
          field.getValue().path("tags").forEach(tag -> usedTags.add(tag.asString()));
        }
      }
    }
    var tags = MAPPER.createArrayNode();
    for (JsonNode tag : spec.get("tags")) {
      if (usedTags.contains(tag.path("name").asString())) {
        tags.add(tag);
      }
    }
    return tags;
  }
}
