package eu.vnagy.hubstitute.server.testsupport;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.atlassian.oai.validator.report.LevelResolver;
import com.atlassian.oai.validator.report.ValidationReport;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Checks responses against the trimmed GitHub descriptions that {@code hubstitute-core} ships on
 * its classpath (DESIGN.md §4), and records which operations were exercised. Each operation is
 * checked against the description it comes from: api.github.com's, or GitHub Enterprise Server's
 * for the GHES-only ones.
 *
 * <p>Responses to paths the description doesn't know (health, unknown paths) aren't checked.
 * Neither are statuses an operation doesn't document, e.g. a {@code 400} for an unsupported API
 * version: GitHub's description doesn't list every error of every operation.
 */
public final class SpecConformance {

  private static final String SCHEMAS = "#/components/schemas/";

  public static final List<String> TRIMMED_SPECS =
      List.of("hubstitute/openapi/api.github.com.json", "hubstitute/openapi/ghes.json");

  /** Where exercised operations go, for {@code OperationCoverageIT}. Set by the build. */
  public static final String EXERCISED_FILE_PROPERTY = "hubstitute.exercised-operations";

  private static final Set<String> HTTP_METHODS =
      Set.of("get", "put", "post", "delete", "patch", "head", "options", "trace");

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Alternatives that overlap with others (see {@link #overlappingOneOfsAsAnyOf}). */
  private static final Set<String> OVERLAPPING =
      Set.of(
          "#/components/schemas/empty-object",
          "#/components/schemas/repository-rule-violation-error");

  private static final List<Operation> OPERATIONS =
      TRIMMED_SPECS.stream().flatMap(name -> operations(readSpec(name)).stream()).toList();

  private static final List<String> VIOLATIONS = new ArrayList<>();
  private static final Set<String> EXERCISED = ConcurrentHashMap.newKeySet();
  private static final Path EXERCISED_FILE = exercisedFile();

  /**
   * A path template of a description, as a regular expression, and that description's validator.
   */
  public record Operation(
      String operationId,
      String method,
      String template,
      Pattern pattern,
      boolean multiSegment,
      OpenApiInteractionValidator validator) {}

  private SpecConformance() {}

  public static void check(
      String method,
      String path,
      int status,
      String contentType,
      Map<String, List<String>> headers,
      byte[] body) {
    Optional<Operation> operation = find(method, path);
    if (operation.isEmpty()) {
      return;
    }
    SimpleResponse.Builder response = SimpleResponse.Builder.status(status).withBody(body);
    if (contentType != null) {
      response.withContentType(contentType);
    }
    headers.forEach(response::withHeader);
    // The validator matches each path parameter to one segment; GitHub's multi-segment ones
    // (a file's path, a ref) may have several. The response doesn't depend on their values.
    String validatedPath =
        operation.get().multiSegment()
            ? operation.get().template().replaceAll("\\{[^}/]+}", "x")
            : path;
    ValidationReport report =
        operation
            .get()
            .validator()
            .validateResponse(
                validatedPath, Request.Method.valueOf(method.toUpperCase()), response.build());
    if (report.hasErrors()) {
      synchronized (VIOLATIONS) {
        VIOLATIONS.add(
            "%s %s -> %d violates %s:%n%s"
                .formatted(
                    method,
                    path,
                    status,
                    operation.get().operationId(),
                    report.getMessages().stream()
                        .map(m -> "  - " + m.getMessage())
                        .reduce("", (a, b) -> a + b + System.lineSeparator())));
      }
    }
    // Redirects count: some operations only answer with one (job logs' 302).
    if (status >= 200 && status < 400) {
      recordExercised(operation.get().operationId());
    }
  }

  /** Returns and forgets the violations found so far. */
  public static List<String> drainViolations() {
    synchronized (VIOLATIONS) {
      List<String> drained = List.copyOf(VIOLATIONS);
      VIOLATIONS.clear();
      return drained;
    }
  }

  /** Every operation of the trimmed description: the implemented ones. */
  public static List<Operation> operations() {
    return OPERATIONS;
  }

  /** Literal path segments win over templates, as in GitHub's routing. */
  static Optional<Operation> find(String method, String path) {
    return OPERATIONS.stream()
        .filter(op -> op.method().equalsIgnoreCase(method))
        .filter(op -> op.pattern().matcher(path).matches())
        .min(Comparator.comparingLong(op -> op.template().chars().filter(c -> c == '{').count()));
  }

  private static void recordExercised(String operationId) {
    if (EXERCISED.add(operationId) && EXERCISED_FILE != null) {
      try {
        Files.writeString(
            EXERCISED_FILE,
            operationId + System.lineSeparator(),
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }

  /** Starts a fresh file per test JVM, so that a stale run can't hide a missing test. */
  private static Path exercisedFile() {
    String property = System.getProperty(EXERCISED_FILE_PROPERTY);
    if (property == null) {
      return null;
    }
    try {
      Path file = Path.of(property);
      Files.createDirectories(file.toAbsolutePath().getParent());
      Files.deleteIfExists(file);
      return file;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String readSpec(String name) {
    try (InputStream in = SpecConformance.class.getClassLoader().getResourceAsStream(name)) {
      if (in == null) {
        throw new IllegalStateException(name + " is not on the classpath");
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * GitHub's description has {@code oneOf}s whose alternatives overlap, so strict {@code oneOf}
   * would refuse every value GitHub really sends. These are checked as {@code anyOf}:
   *
   * <ul>
   *   <li>{@code empty-object} allows any object, so a commit's {@code author} (a {@code
   *       simple-user} or {@code empty-object}) matches both, and so does {@code null} for a
   *       nullable one.
   *   <li>{@code repository-rule-violation-error} is a {@code basic-error} with an optional {@code
   *       metadata}, so any error body matches both.
   * </ul>
   */
  private static void overlappingOneOfsAsAnyOf(JsonNode node) {
    if (node instanceof ObjectNode object) {
      JsonNode oneOf = object.get("oneOf");
      if (oneOf != null
          && oneOf
              .valueStream()
              .anyMatch(
                  alternative -> OVERLAPPING.contains(alternative.path("$ref").asString("")))) {
        object.remove("oneOf");
        object.set("anyOf", oneOf);
      }
    }
    for (JsonNode child : node) {
      overlappingOneOfsAsAnyOf(child);
    }
  }

  /**
   * A nullable reference, {@code {nullable: true, allOf: [{$ref: …}]}} (a label's {@code
   * archived_by}), loses its {@code nullable} when the validator resolves the {@code allOf}, so
   * {@code null} is refused. It's checked as the referenced schema, inlined, and nullable.
   */
  private static void nullableReferences(JsonNode node, ObjectNode schemas) {
    if (node instanceof ObjectNode object
        && object.path("nullable").asBoolean(false)
        && object.path("allOf").size() == 1
        && object.path("allOf").get(0).path("$ref").asString("").startsWith(SCHEMAS)) {
      String name = object.path("allOf").get(0).path("$ref").asString().substring(SCHEMAS.length());
      object.remove("allOf");
      schemas
          .get(name)
          .properties()
          .forEach(member -> object.putIfAbsent(member.getKey(), member.getValue().deepCopy()));
    }
    for (JsonNode child : node) {
      nullableReferences(child, schemas);
    }
  }

  /**
   * Some schemas require a property they don't declare (a pull request's labels require {@code
   * archived_at}); GitHub doesn't send what isn't declared, so such requirements are dropped.
   */
  private static void undeclaredRequiredProperties(JsonNode node) {
    if (node instanceof ObjectNode object
        && object.path("required").isArray()
        && object.path("properties").isObject()
        && object.path("allOf").isMissingNode()) {
      JsonNode properties = object.get("properties");
      var required = (tools.jackson.databind.node.ArrayNode) object.get("required");
      for (int i = required.size() - 1; i >= 0; i--) {
        if (!properties.has(required.get(i).asString())) {
          required.remove(i);
        }
      }
    }
    for (JsonNode child : node) {
      undeclaredRequiredProperties(child);
    }
  }

  /**
   * GitHub Enterprise Server's description serves its paths under {@code /api/v3}; hubstitute
   * serves every path at the root (DESIGN.md §14), so the validator gets a server at the root.
   */
  private static List<Operation> operations(String spec) {
    ObjectNode root = (ObjectNode) JSON.readTree(spec);
    root.putArray("servers").addObject().put("url", "http://localhost");
    overlappingOneOfsAsAnyOf(root);
    nullableReferences(root, (ObjectNode) root.path("components").path("schemas"));
    undeclaredRequiredProperties(root);
    // An allOf is checked as the one schema it stands for: checked part by part, the validator
    // refuses every property of one part as "additional" to the others (issues/update's answer).
    OpenApiInteractionValidator validator =
        OpenApiInteractionValidator.createForInlineApiSpecification(root.toString())
            .withResolveCombinators(true)
            .withLevelResolver(
                LevelResolver.create()
                    .withLevel("validation.response.status.unknown", ValidationReport.Level.IGNORE)
                    .build())
            .build();
    JsonNode paths = root.path("paths");
    List<Operation> operations = new ArrayList<>();
    for (Map.Entry<String, JsonNode> path : paths.properties()) {
      for (Map.Entry<String, JsonNode> method : path.getValue().properties()) {
        if (HTTP_METHODS.contains(method.getKey())) {
          Set<String> multiSegment =
              multiSegmentParameters(root, path.getValue(), method.getValue());
          String regex = Pattern.quote(path.getKey());
          for (String name : multiSegment) {
            regex = regex.replace("{" + name + "}", "\\E.+\\Q");
          }
          regex = regex.replaceAll("\\{[^}/]+}", "\\\\E[^/]+\\\\Q");
          operations.add(
              new Operation(
                  method.getValue().path("operationId").asString(),
                  method.getKey(),
                  path.getKey(),
                  Pattern.compile(regex),
                  !multiSegment.isEmpty(),
                  validator));
        }
      }
    }
    return List.copyOf(operations);
  }

  /**
   * The path parameters GitHub marks {@code x-multi-segment}: their values may contain slashes
   * ({@code contents/{path}} with {@code docs/readme.md}).
   */
  private static Set<String> multiSegmentParameters(
      JsonNode root, JsonNode pathItem, JsonNode operation) {
    Set<String> names = new HashSet<>();
    for (JsonNode parameters : List.of(pathItem.path("parameters"), operation.path("parameters"))) {
      for (JsonNode parameter : parameters) {
        JsonNode resolved = parameter;
        String ref = parameter.path("$ref").asString("");
        if (ref.startsWith("#/components/parameters/")) {
          resolved =
              root.path("components")
                  .path("parameters")
                  .path(ref.substring("#/components/parameters/".length()));
        }
        if (resolved.path("in").asString("").equals("path")
            && resolved.path("x-multi-segment").asBoolean(false)) {
          names.add(resolved.path("name").asString());
        }
      }
    }
    return names;
  }

  static Collection<String> exercised() {
    return Set.copyOf(EXERCISED);
  }
}
