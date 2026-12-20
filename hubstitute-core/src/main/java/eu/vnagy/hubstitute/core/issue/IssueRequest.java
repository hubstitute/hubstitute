package eu.vnagy.hubstitute.core.issue;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

/**
 * What a create ({@code POST …/issues}) or update ({@code PATCH …/issues/{number}}) request asks
 * for. The body is read as a JSON tree, because an update changes only what the body has, and
 * {@code null} means something else than leaving a property out.
 *
 * <p>Properties hubstitute doesn't model are handled as GitHub documents it for repositories
 * without them: {@code status} and {@code issue_field_values} are ignored, as when issue statuses
 * and fields aren't available. Milestones, issue types and sub-issues can't be set: asking for one
 * is refused (see {@link Issues}). Unknown properties are ignored.
 *
 * @param title the new title, or {@code null} to keep it
 * @param body whether the body changes, and to what
 * @param state the requested state, or {@code null} to keep it
 * @param stateReason the requested {@code state_reason}, or {@code null}
 * @param assignees the requested assignees' logins, or {@code null} to keep them
 * @param milestone whether a milestone was asked for (not {@code null})
 * @param labels the requested labels' names, or {@code null} to keep them
 * @param type whether an issue type was asked for (not {@code null})
 * @param parentIssue whether a parent issue was asked for
 */
record IssueRequest(
    String title,
    Change<String> body,
    IssueState state,
    String stateReason,
    List<String> assignees,
    boolean milestone,
    List<String> labels,
    boolean type,
    boolean parentIssue) {

  static final String RESOURCE = "Issue";

  private static final Set<String> STATE_REASONS =
      Set.of("completed", "not_planned", "duplicate", "reopened");

  /** A property that changes, to {@code value}, or doesn't change at all. */
  record Change<T>(boolean changes, T value) {
    static <T> Change<T> none() {
      return new Change<>(false, null);
    }
  }

  /** A create request: it needs a title. */
  static IssueRequest create(JsonNode body) {
    IssueRequest request = parse(body);
    if (request.title() == null) {
      throw ApiException.validationFailed(FieldError.missing(RESOURCE, "title"));
    }
    return request;
  }

  /** An update request: only what the body has changes. */
  static IssueRequest update(JsonNode body) {
    return parse(body);
  }

  private static IssueRequest parse(JsonNode body) {
    if (body == null || !body.isObject()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Problems parsing JSON");
    }
    return new IssueRequest(
        title(body),
        body.has("body") ? new Change<>(true, body(body, RESOURCE, "body")) : Change.none(),
        state(body),
        stateReason(body),
        assignees(body),
        isSet(body, "milestone"),
        labels(body),
        isSet(body, "type"),
        isSet(body, "parent_issue_id"));
  }

  /**
   * A string, or a number, as the description allows. A blank title is a missing one; GitHub
   * requires one.
   */
  private static String title(JsonNode body) {
    if (!body.has("title")) {
      return null;
    }
    JsonNode title = body.get("title");
    String value;
    if (title.isString()) {
      value = title.stringValue();
    } else if (title.isIntegralNumber()) {
      value = title.asString();
    } else if (title.isNull()) {
      throw ApiException.validationFailed(FieldError.missing(RESOURCE, "title"));
    } else {
      throw invalid("title");
    }
    if (value.isBlank()) {
      throw ApiException.validationFailed(FieldError.missing(RESOURCE, "title"));
    }
    if (value.length() > Issue.MAX_TITLE_LENGTH) {
      throw invalid("title");
    }
    return value;
  }

  /** A body: a string, or {@code null} for none; at most GitHub's 65536 characters. */
  static String body(JsonNode body, String resource, String field) {
    JsonNode value = body.get(field);
    if (value.isNull()) {
      return null;
    }
    if (!value.isString() || value.stringValue().length() > Issue.MAX_BODY_LENGTH) {
      throw ApiException.validationFailed(FieldError.invalid(resource, field));
    }
    return value.stringValue();
  }

  private static IssueState state(JsonNode body) {
    if (!body.has("state")) {
      return null;
    }
    return switch (body.get("state").isString() ? body.get("state").stringValue() : "") {
      case "open" -> IssueState.OPEN;
      case "closed" -> IssueState.CLOSED;
      default -> throw invalid("state");
    };
  }

  private static String stateReason(JsonNode body) {
    JsonNode reason = body.path("state_reason");
    if (reason.isMissingNode() || reason.isNull()) {
      return null;
    }
    if (!reason.isString() || !STATE_REASONS.contains(reason.stringValue())) {
      throw invalid("state_reason");
    }
    return reason.stringValue();
  }

  private static List<String> assignees(JsonNode body) {
    if (!body.has("assignees")) {
      return null;
    }
    JsonNode assignees = body.get("assignees");
    if (!assignees.isArray()) {
      throw invalid("assignees");
    }
    List<String> logins = new ArrayList<>();
    for (JsonNode assignee : assignees) {
      if (!assignee.isString()) {
        throw invalid("assignees");
      }
      logins.add(assignee.stringValue());
    }
    return logins;
  }

  /** Names, or objects with a {@code name}, as the description allows. */
  private static List<String> labels(JsonNode body) {
    JsonNode labels = body.path("labels");
    if (labels.isMissingNode() || labels.isNull()) {
      return null;
    }
    if (!labels.isArray()) {
      throw invalid("labels");
    }
    List<String> names = new ArrayList<>();
    for (JsonNode label : labels) {
      JsonNode name = label.isObject() ? label.path("name") : label;
      if (!name.isString() || name.stringValue().isBlank()) {
        throw invalid("labels");
      }
      names.add(name.stringValue());
    }
    return names;
  }

  private static boolean isSet(JsonNode body, String field) {
    return body.has(field) && !body.get(field).isNull();
  }

  static ApiException invalid(String field) {
    return ApiException.validationFailed(FieldError.invalid(RESOURCE, field));
  }
}
