package eu.vnagy.hubstitute.core.repo;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.github.model.ReposUpdateRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

/**
 * The changes a {@code PATCH /repos/{owner}/{repo}} asks for. Only the properties the body has
 * change, so the body is read as a JSON tree: the generated request record fills in defaults for
 * missing properties, and can't tell "absent" from "false".
 *
 * <p>Properties hubstitute doesn't model ({@code security_and_analysis}) and unknown ones are
 * ignored, as GitHub ignores unknown properties.
 */
public final class RepoChanges {

  private static final String RESOURCE = "Repository";

  private static final Map<String, BiConsumer<Repo, Boolean>> FLAGS =
      Map.ofEntries(
          Map.entry("has_issues", Repo::setHasIssues),
          Map.entry("has_projects", Repo::setHasProjects),
          Map.entry("has_wiki", Repo::setHasWiki),
          Map.entry("has_pull_requests", Repo::setHasPullRequests),
          Map.entry("is_template", Repo::setTemplate),
          Map.entry("allow_squash_merge", Repo::setAllowSquashMerge),
          Map.entry("allow_merge_commit", Repo::setAllowMergeCommit),
          Map.entry("allow_rebase_merge", Repo::setAllowRebaseMerge),
          Map.entry("allow_auto_merge", Repo::setAllowAutoMerge),
          Map.entry("delete_branch_on_merge", Repo::setDeleteBranchOnMerge),
          Map.entry("allow_update_branch", Repo::setAllowUpdateBranch),
          Map.entry("allow_forking", Repo::setAllowForking),
          Map.entry("web_commit_signoff_required", Repo::setWebCommitSignoffRequired),
          Map.entry("use_squash_pr_title_as_default", RepoChanges::useSquashPrTitleAsDefault));

  private static final Map<String, Enumerated> ENUMS =
      Map.of(
          "pull_request_creation_policy",
          new Enumerated(
              v -> ReposUpdateRequest.PullRequestCreationPolicyEnum.fromValue(v).getValue(),
              Repo::setPullRequestCreationPolicy),
          "squash_merge_commit_title",
          new Enumerated(
              v -> ReposUpdateRequest.SquashMergeCommitTitleEnum.fromValue(v).getValue(),
              Repo::setSquashMergeCommitTitle),
          "squash_merge_commit_message",
          new Enumerated(
              v -> ReposUpdateRequest.SquashMergeCommitMessageEnum.fromValue(v).getValue(),
              Repo::setSquashMergeCommitMessage),
          "merge_commit_title",
          new Enumerated(
              v -> ReposUpdateRequest.MergeCommitTitleEnum.fromValue(v).getValue(),
              Repo::setMergeCommitTitle),
          "merge_commit_message",
          new Enumerated(
              v -> ReposUpdateRequest.MergeCommitMessageEnum.fromValue(v).getValue(),
              Repo::setMergeCommitMessage),
          "visibility",
          new Enumerated(
              v -> ReposUpdateRequest.VisibilityEnum.fromValue(v).getValue(),
              (repo, v) -> repo.setVisibility(RepoVisibility.valueOf(v.toUpperCase()))));

  private record Enumerated(Function<String, String> parse, BiConsumer<Repo, String> set) {}

  private final String name;
  private final String defaultBranch;
  private final Boolean archived;
  private final List<Consumer<Repo>> settings;

  private RepoChanges(
      String name, String defaultBranch, Boolean archived, List<Consumer<Repo>> settings) {
    this.name = name;
    this.defaultBranch = defaultBranch;
    this.archived = archived;
    this.settings = List.copyOf(settings);
  }

  /** Reads a {@code PATCH} body. A property of the wrong type is a {@code 422} for it. */
  public static RepoChanges parse(JsonNode body) {
    if (body == null) {
      return new RepoChanges(null, null, null, List.of());
    }
    if (!body.isObject()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Problems parsing JSON");
    }
    List<Consumer<Repo>> settings = new ArrayList<>();
    FLAGS.forEach((field, setter) -> {
      if (body.has(field)) {
        boolean value = flag(body, field);
        settings.add(repo -> setter.accept(repo, value));
      }
    });
    ENUMS.forEach((field, enumerated) -> {
      if (body.has(field)) {
        String value = enumValue(body, field, enumerated.parse());
        settings.add(repo -> enumerated.set().accept(repo, value));
      }
    });
    if (body.has("private")) {
      boolean isPrivate = flag(body, "private");
      // "visibility" wins when both are there, as it's the newer of the two.
      settings.addFirst(
          repo -> repo.setVisibility(isPrivate ? RepoVisibility.PRIVATE : RepoVisibility.PUBLIC));
    }
    if (body.has("description")) {
      String description = nullableString(body, "description");
      settings.add(repo -> repo.setDescription(description));
    }
    if (body.has("homepage")) {
      String homepage = nullableString(body, "homepage");
      settings.add(repo -> repo.setHomepage(homepage));
    }
    return new RepoChanges(
        body.has("name") ? string(body, "name") : null,
        body.has("default_branch") ? string(body, "default_branch") : null,
        body.has("archived") ? flag(body, "archived") : null,
        settings);
  }

  /** The new name, or {@code null} to keep it. */
  String name() {
    return name;
  }

  /** The new default branch, or {@code null} to keep it. */
  String defaultBranch() {
    return defaultBranch;
  }

  /** Whether to archive or unarchive, or {@code null} to leave it. */
  Boolean archived() {
    return archived;
  }

  void applySettings(Repo repo) {
    settings.forEach(setting -> setting.accept(repo));
  }

  /**
   * The deprecated {@code use_squash_pr_title_as_default}: GitHub documents it as the same as
   * {@code squash_merge_commit_title} {@code PR_TITLE} (or back to the default).
   */
  private static void useSquashPrTitleAsDefault(Repo repo, boolean value) {
    repo.setSquashMergeCommitTitle(value ? "PR_TITLE" : "COMMIT_OR_PR_TITLE");
  }

  private static boolean flag(JsonNode body, String field) {
    JsonNode value = body.get(field);
    if (!value.isBoolean()) {
      throw invalid(field);
    }
    return value.booleanValue();
  }

  private static String string(JsonNode body, String field) {
    JsonNode value = body.get(field);
    if (!value.isString()) {
      throw invalid(field);
    }
    return value.stringValue();
  }

  private static String nullableString(JsonNode body, String field) {
    return body.get(field).isNull() ? null : string(body, field);
  }

  private static String enumValue(JsonNode body, String field, Function<String, String> parse) {
    try {
      return parse.apply(string(body, field));
    } catch (IllegalArgumentException e) {
      throw invalid(field);
    }
  }

  private static ApiException invalid(String field) {
    return ApiException.validationFailed(FieldError.invalid(RESOURCE, field));
  }
}
