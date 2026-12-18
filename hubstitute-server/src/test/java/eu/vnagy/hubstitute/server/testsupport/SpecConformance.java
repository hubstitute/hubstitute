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

  public static final List<String> TRIMMED_SPECS =
      List.of("hubstitute/openapi/api.github.com.json", "hubstitute/openapi/ghes.json");

  /** Where exercised operations go, for {@code OperationCoverageIT}. Set by the build. */
  public static final String EXERCISED_FILE_PROPERTY = "hubstitute.exercised-operations";

  private static final Set<String> HTTP_METHODS =
      Set.of("get", "put", "post", "delete", "patch", "head", "options", "trace");

  private static final JsonMapper JSON = JsonMapper.builder().build();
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
    ValidationReport report =
        operation
            .get()
            .validator()
            .validateResponse(path, Request.Method.valueOf(method.toUpperCase()), response.build());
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
    if (status >= 200 && status < 300) {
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
   * GitHub's description has {@code oneOf}s whose alternatives overlap: {@code empty-object} allows
   * any object, so a commit's {@code author} (a {@code simple-user} or {@code empty-object}) would
   * match both, and so would {@code null} for a nullable one. Strict {@code oneOf} would refuse
   * every value GitHub really sends, so these are checked as {@code anyOf}.
   */
  private static void overlappingOneOfsAsAnyOf(JsonNode node) {
    if (node instanceof ObjectNode object) {
      JsonNode oneOf = object.get("oneOf");
      if (oneOf != null
          && oneOf
              .valueStream()
              .anyMatch(alternative ->
                  alternative
                      .path("$ref")
                      .asString("")
                      .equals("#/components/schemas/empty-object"))) {
        object.remove("oneOf");
        object.set("anyOf", oneOf);
      }
    }
    for (JsonNode child : node) {
      overlappingOneOfsAsAnyOf(child);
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
    OpenApiInteractionValidator validator =
        OpenApiInteractionValidator.createForInlineApiSpecification(root.toString())
            .withLevelResolver(
                LevelResolver.create()
                    .withLevel("validation.response.status.unknown", ValidationReport.Level.IGNORE)
                    .build())
            .build();
    JsonNode paths = root.path("paths");
    List<Operation> operations = new ArrayList<>();
    for (Map.Entry<String, JsonNode> path : paths.properties()) {
      String regex = Pattern.quote(path.getKey()).replaceAll("\\{[^}/]+}", "\\\\E[^/]+\\\\Q");
      for (Map.Entry<String, JsonNode> method : path.getValue().properties()) {
        if (HTTP_METHODS.contains(method.getKey())) {
          operations.add(
              new Operation(
                  method.getValue().path("operationId").asString(),
                  method.getKey(),
                  path.getKey(),
                  Pattern.compile(regex),
                  validator));
        }
      }
    }
    return List.copyOf(operations);
  }

  static Collection<String> exercised() {
    return Set.copyOf(EXERCISED);
  }
}
