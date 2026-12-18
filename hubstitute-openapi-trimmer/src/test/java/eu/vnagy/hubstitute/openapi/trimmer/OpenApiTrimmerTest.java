package eu.vnagy.hubstitute.openapi.trimmer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs the trimmer through its command-line entry point, the way the build runs it, and inspects
 * the file it writes.
 */
class OpenApiTrimmerTest {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  @TempDir Path tempDir;

  @Test
  void trimsTheVendoredGitHubDescription() throws IOException {
    Path githubSpec = Path.of(System.getProperty("hubstitute.openapi.spec"));

    JsonNode trimmed = trim(githubSpec, "users/get-authenticated");

    assertThat(names(trimmed.get("paths"))).containsExactly("/user");
    assertThat(names(trimmed.get("paths").get("/user"))).containsExactly("get");
    assertThat(names(trimmed.get("components").get("schemas")))
        .contains("private-user", "public-user", "basic-error")
        .doesNotContain("repository", "issue", "pull-request");
    assertThat(trimmed.has("x-webhooks")).isFalse();
    assertThat(trimmed.get("tags"))
        .extracting(tag -> tag.get("name").asString())
        .containsExactly("users");
    assertEveryRefResolves(trimmed);
  }

  @Test
  void keepsOnlyListedOperationsAndWhatTheyReference() throws IOException {
    JsonNode trimmed = trim(fixture(), "# comment", "", "  pets/get  ");

    assertThat(names(trimmed.get("paths"))).containsExactly("/pets/{pet_id}");
    JsonNode pathItem = trimmed.get("paths").get("/pets/{pet_id}");
    assertThat(names(pathItem)).containsExactly("summary", "parameters", "get");

    JsonNode components = trimmed.get("components");
    assertThat(names(components)).containsExactly("schemas", "parameters", "responses");
    // Original order is kept. "bird" is only reachable through the discriminator mapping,
    // "toy" only transitively through "cat", "error" only through a response component.
    assertThat(names(components.get("schemas")))
        .containsExactly("cat", "toy", "dog", "bird", "error");
    assertThat(names(components.get("parameters"))).containsExactly("pet-id");
    assertThat(names(components.get("responses"))).containsExactly("not/found");

    assertThat(trimmed.has("x-webhooks")).isFalse();
    assertThat(trimmed.get("tags"))
        .extracting(tag -> tag.get("name").asString())
        .containsExactly("pets");
    assertThat(trimmed.get("info").get("title").asString()).isEqualTo("trimmer fixture");
    assertEveryRefResolves(trimmed);
  }

  @Test
  void keepsSeveralOperationsOnDifferentPaths() throws IOException {
    JsonNode trimmed = trim(fixture(), "owners/list", "pets/delete");

    assertThat(names(trimmed.get("paths"))).containsExactly("/pets/{pet_id}", "/owners");
    assertThat(names(trimmed.get("paths").get("/pets/{pet_id}")))
        .containsExactly("summary", "parameters", "delete");
    assertThat(names(trimmed.get("components").get("schemas")))
        .containsExactly("owner", "cat", "toy");
    assertThat(trimmed.get("tags"))
        .extracting(tag -> tag.get("name").asString())
        .containsExactly("pets", "owners");
  }

  @Test
  void anEmptyListKeepsNothing() throws IOException {
    JsonNode trimmed = trim(fixture(), "# nothing implemented yet");

    assertThat(trimmed.get("paths").isEmpty()).isTrue();
    assertThat(trimmed.get("components").isEmpty()).isTrue();
    assertThat(trimmed.get("tags").isEmpty()).isTrue();
  }

  @Test
  void aDescriptionWithoutTagsGetsNoTags() throws IOException {
    Path spec = tempDir.resolve("no-tags.json");
    Files.writeString(
        spec,
        """
        {"openapi": "3.0.3", "paths": {"/": {"get": {"operationId": "root"}}}}
        """);

    JsonNode trimmed = trim(spec, "root");

    assertThat(trimmed.has("tags")).isFalse();
    assertThat(names(trimmed.get("paths"))).containsExactly("/");
  }

  @Test
  void failsOnUnknownOperations() {
    assertThatThrownBy(() -> trim(fixture(), "pets/get", "pets/fly", "owners/adopt"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Unknown operationIds: [owners/adopt, pets/fly]");
  }

  @Test
  void failsOnDuplicateOperations() {
    assertThatThrownBy(() -> trim(fixture(), "pets/get", "pets/get"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageEndingWith(": pets/get")
        .hasMessageContaining("Duplicate operationId");
  }

  @Test
  void failsOnReferencesToMissingComponents() {
    assertThatThrownBy(() -> trim(fixture(), "broken/missing-component"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Unresolvable reference: #/components/responses/does-not-exist");
  }

  @Test
  void failsOnExternalReferences() {
    assertThatThrownBy(() -> trim(fixture(), "broken/external-ref"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Unsupported reference: other-file.json#/components/responses/ok");
  }

  @Test
  void failsOnReferencesIntoAComponent() {
    assertThatThrownBy(() -> trim(fixture(), "broken/deep-ref"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Unsupported reference: #/components/schemas/cat/properties/name");
  }

  @Test
  void failsOnWrongArguments() {
    assertThatThrownBy(() -> OpenApiTrimmer.main(new String[] {"only-one"}))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("Usage: OpenApiTrimmer");
  }

  private JsonNode trim(Path spec, String... operationLines) throws IOException {
    Path operations = tempDir.resolve("operations.txt");
    Files.write(operations, List.of(operationLines));
    Path output = tempDir.resolve("out/nested/trimmed.json");

    OpenApiTrimmer.main(new String[] {spec.toString(), operations.toString(), output.toString()});

    return MAPPER.readTree(output.toFile());
  }

  private static Path fixture() {
    try {
      return Path.of(
          Objects.requireNonNull(OpenApiTrimmerTest.class.getResource("/fixture-spec.json"))
              .toURI());
    } catch (URISyntaxException e) {
      throw new IllegalStateException(e);
    }
  }

  private static List<String> names(JsonNode node) {
    return new ArrayList<>(node.propertyNames());
  }

  /** The trimmed description is self-contained: every reference points at a kept component. */
  private static void assertEveryRefResolves(JsonNode spec) {
    List<String> refs = new ArrayList<>();
    collectRefs(spec, refs);
    assertThat(refs).isNotEmpty();
    for (String ref : refs) {
      assertThat(spec.at(ref.substring(1)).isMissingNode()).as("%s resolves", ref).isFalse();
    }
  }

  private static void collectRefs(JsonNode node, List<String> refs) {
    if (node.isObject()) {
      node.properties()
          .forEach(field -> {
            if (field.getKey().equals("$ref")) {
              refs.add(field.getValue().asString());
            } else {
              collectRefs(field.getValue(), refs);
            }
          });
    } else if (node.isArray()) {
      node.forEach(child -> collectRefs(child, refs));
    }
  }
}
