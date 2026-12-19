package eu.vnagy.hubstitute.core.pull;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.issue.Issue;
import eu.vnagy.hubstitute.core.issue.IssueState;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

/**
 * What a create ({@code POST …/pulls}) or update ({@code PATCH …/pulls/{number}}) request asks for,
 * read as a JSON tree: an update changes only what the body has. Unknown properties are ignored.
 *
 * @param title the title, or {@code null} to keep it (or, on create, to take the issue's)
 * @param body whether the body changes
 * @param bodyValue the new body, if it changes
 * @param head the head branch, as given ({@code branch} or {@code owner:branch})
 * @param headRepo the head repository's name, or {@code null}
 * @param base the base branch, or {@code null} to keep it
 * @param state the requested state, or {@code null} to keep it
 * @param draft whether it's a draft, or {@code null}
 * @param maintainerCanModify or {@code null} to keep it
 * @param issue the number of an issue to turn into a pull request, or {@code null}
 */
record PullRequestRequest(
    String title,
    boolean body,
    String bodyValue,
    String head,
    String headRepo,
    String base,
    IssueState state,
    Boolean draft,
    Boolean maintainerCanModify,
    Integer issue) {

  static final String RESOURCE = "PullRequest";

  /** A create request: it needs a head, a base, and a title or an issue. */
  static PullRequestRequest create(JsonNode json) {
    PullRequestRequest request = parse(json);
    if (request.head() == null) {
      throw ApiException.validationFailed(FieldError.missing(RESOURCE, "head"));
    }
    if (request.base() == null) {
      throw ApiException.validationFailed(FieldError.missing(RESOURCE, "base"));
    }
    if (request.title() == null && request.issue() == null) {
      throw ApiException.validationFailed(FieldError.missing(RESOURCE, "title"));
    }
    return request;
  }

  static PullRequestRequest update(JsonNode json) {
    return parse(json);
  }

  private static PullRequestRequest parse(JsonNode json) {
    if (json == null || !json.isObject()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Problems parsing JSON");
    }
    return new PullRequestRequest(
        title(json),
        json.has("body"),
        json.has("body") ? body(json) : null,
        string(json, "head"),
        string(json, "head_repo"),
        string(json, "base"),
        state(json),
        bool(json, "draft"),
        bool(json, "maintainer_can_modify"),
        issue(json));
  }

  /** A blank title is a missing one, as for issues. */
  private static String title(JsonNode json) {
    if (!json.has("title")) {
      return null;
    }
    JsonNode title = json.get("title");
    if (title.isNull() || title.isString() && title.stringValue().isBlank()) {
      throw ApiException.validationFailed(FieldError.missing(RESOURCE, "title"));
    }
    if (!title.isString() || title.stringValue().length() > Issue.MAX_TITLE_LENGTH) {
      throw invalid("title");
    }
    return title.stringValue();
  }

  private static String body(JsonNode json) {
    JsonNode body = json.get("body");
    if (body.isNull()) {
      return null;
    }
    if (!body.isString() || body.stringValue().length() > Issue.MAX_BODY_LENGTH) {
      throw invalid("body");
    }
    return body.stringValue();
  }

  private static IssueState state(JsonNode json) {
    if (!json.has("state")) {
      return null;
    }
    return switch (json.get("state").isString() ? json.get("state").stringValue() : "") {
      case "open" -> IssueState.OPEN;
      case "closed" -> IssueState.CLOSED;
      default -> throw invalid("state");
    };
  }

  /** A string; absent or {@code null}, none. */
  private static String string(JsonNode json, String field) {
    JsonNode value = json.path(field);
    if (value.isMissingNode() || value.isNull()) {
      return null;
    }
    if (!value.isString() || value.stringValue().isEmpty()) {
      throw invalid(field);
    }
    return value.stringValue();
  }

  private static Boolean bool(JsonNode json, String field) {
    JsonNode value = json.path(field);
    if (value.isMissingNode() || value.isNull()) {
      return null;
    }
    if (!value.isBoolean()) {
      throw invalid(field);
    }
    return value.booleanValue();
  }

  private static Integer issue(JsonNode json) {
    JsonNode value = json.path("issue");
    if (value.isMissingNode() || value.isNull()) {
      return null;
    }
    if (!value.isIntegralNumber() || !value.canConvertToInt()) {
      throw invalid("issue");
    }
    return value.intValue();
  }

  static ApiException invalid(String field) {
    return ApiException.validationFailed(FieldError.invalid(RESOURCE, field));
  }

  static ApiException custom(String message) {
    return ApiException.validationFailed(FieldError.custom(RESOURCE, null, message));
  }
}
