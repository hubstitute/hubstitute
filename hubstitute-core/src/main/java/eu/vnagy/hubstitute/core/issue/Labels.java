package eu.vnagy.hubstitute.core.issue;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.Repos;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Labels: a repository's, and on its issues and pull requests (DESIGN.md §5, "Labels").
 *
 * <p>Whoever may read a repository reads its labels; changing them, and labelling issues, takes
 * push access. Adding a label the repository doesn't have makes it, as GitHub does.
 */
@Service
public class Labels {

  private static final String LABEL = "Label";
  private static final Pattern COLOR = Pattern.compile("#?[0-9a-fA-F]{6}");
  private static final String PUSH = "Must have push access to Repository.";

  private final Repos repos;
  private final Issues issues;
  private final LabelRepository labels;

  public Labels(Repos repos, Issues issues, LabelRepository labels) {
    this.repos = repos;
    this.issues = issues;
    this.labels = labels;
  }

  @Transactional(readOnly = true)
  public List<Label> list(String owner, String name, AuthenticatedAccount caller) {
    return labels.all(repos.get(owner, name, caller).repo());
  }

  @Transactional(readOnly = true)
  public Label get(String owner, String name, String label, AuthenticatedAccount caller) {
    return label(repos.get(owner, name, caller).repo(), label);
  }

  /** {@code issues/create-label}: without a colour, GitHub's default one. */
  @Transactional
  public Label create(String owner, String name, AuthenticatedAccount caller, JsonNode body) {
    Repo repo = repos.requireWrite(owner, name, caller).repo();
    requireObject(body);
    String labelName = string(body, "name");
    if (labelName == null || labelName.isBlank()) {
      throw ApiException.validationFailed(FieldError.missing(LABEL, "name"));
    }
    String color = color(body);
    String description = description(body);
    if (labels.find(repo, labelName).isPresent()) {
      throw ApiException.validationFailed(FieldError.alreadyExists(LABEL, "name"));
    }
    Label label =
        new Label(repo, labelName, color == null ? Label.DEFAULT_COLOR : color, description);
    labels.save(label);
    return label;
  }

  /**
   * {@code issues/update-label}: {@code new_name} renames it ({@code name} too, which {@code
   * hub4j/github-api} sends).
   */
  @Transactional
  public Label update(
      String owner, String name, String labelName, AuthenticatedAccount caller, JsonNode body) {
    Repo repo = repos.requireWrite(owner, name, caller).repo();
    Label label = label(repo, labelName);
    requireObject(body);
    String newName = string(body, "new_name");
    if (newName == null) {
      newName = string(body, "name");
    }
    String color = color(body);
    String description = description(body);
    if (newName != null && !newName.isBlank() && !newName.equals(label.getName())) {
      labels
          .find(repo, newName)
          .filter(other -> !other.getId().equals(label.getId()))
          .ifPresent(other -> {
            throw ApiException.validationFailed(FieldError.alreadyExists(LABEL, "name"));
          });
      label.setName(newName);
    }
    if (color != null) {
      label.setColor(color);
    }
    if (body.has("description")) {
      label.setDescription(description);
    }
    labels.save(label);
    return label;
  }

  /** {@code issues/delete-label}: off every issue too. */
  @Transactional
  public void delete(String owner, String name, String labelName, AuthenticatedAccount caller) {
    Repo repo = repos.requireWrite(owner, name, caller).repo();
    labels.delete(label(repo, labelName));
  }

  @Transactional(readOnly = true)
  public List<Label> onIssue(
      String owner, String name, String number, AuthenticatedAccount caller) {
    return issues.issue(issues.readable(owner, name, caller).repo(), number).getLabels();
  }

  /** {@code issues/add-labels}: to those it has. */
  @Transactional
  public List<Label> add(
      String owner, String name, String number, AuthenticatedAccount caller, JsonNode body) {
    Issue issue = labelable(owner, name, number, caller);
    List<String> names = names(body);
    if (names.isEmpty()) {
      throw ApiException.validationFailed(FieldError.missing(LABEL, "labels"));
    }
    List<Label> labelled = new ArrayList<>(issue.getLabels());
    for (Label label : labels.findOrCreate(issue.getRepository(), names)) {
      if (labelled.stream().noneMatch(had -> had.getId().equals(label.getId()))) {
        labelled.add(label);
      }
    }
    issues.relabel(issue, labelled, caller);
    return issue.getLabels();
  }

  /** {@code issues/set-labels}: instead of those it has; none removes all. */
  @Transactional
  public List<Label> set(
      String owner, String name, String number, AuthenticatedAccount caller, JsonNode body) {
    Issue issue = labelable(owner, name, number, caller);
    issues.relabel(issue, labels.findOrCreate(issue.getRepository(), names(body)), caller);
    return issue.getLabels();
  }

  /** {@code issues/remove-label}: what's left; {@code 404} if the issue doesn't have it. */
  @Transactional
  public List<Label> remove(
      String owner, String name, String number, String labelName, AuthenticatedAccount caller) {
    Issue issue = labelable(owner, name, number, caller);
    String key = Label.key(labelName);
    List<Label> had = issue.getLabels();
    List<Label> left = had.stream().filter(label -> !label.getNameKey().equals(key)).toList();
    if (left.size() == had.size()) {
      throw new ApiException(HttpStatus.NOT_FOUND, "Label does not exist");
    }
    issues.relabel(issue, left, caller);
    return issue.getLabels();
  }

  @Transactional
  public void removeAll(String owner, String name, String number, AuthenticatedAccount caller) {
    Issue issue = labelable(owner, name, number, caller);
    issues.relabel(issue, List.of(), caller);
  }

  /** An issue the caller may label: with push access. */
  private Issue labelable(String owner, String name, String number, AuthenticatedAccount caller) {
    Repos.Visible visible = issues.participating(owner, name, caller);
    Issue issue = issues.issue(visible.repo(), number);
    if (!Issues.canTriage(visible)) {
      throw ApiException.forbidden(PUSH);
    }
    return issue;
  }

  private Label label(Repo repo, String name) {
    return labels.find(repo, name).orElseThrow(ApiException::notFound);
  }

  /**
   * The label names of an add or set request: as the description allows, a name, a list of names or
   * of objects with a {@code name}, or an object with such a list as {@code labels}.
   */
  private static List<String> names(JsonNode body) {
    if (body == null) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Problems parsing JSON");
    }
    JsonNode given = body;
    if (body.isObject()) {
      given = body.path("labels");
      if (given.isMissingNode() || given.isNull()) {
        throw ApiException.validationFailed(FieldError.missing(LABEL, "labels"));
      }
    }
    if (given.isString()) {
      return List.of(given.stringValue());
    }
    if (!given.isArray()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Problems parsing JSON");
    }
    List<String> names = new ArrayList<>();
    for (JsonNode label : given) {
      JsonNode labelName = label.isObject() ? label.path("name") : label;
      if (!labelName.isString() || labelName.stringValue().isBlank()) {
        throw ApiException.validationFailed(FieldError.invalid(LABEL, "labels"));
      }
      names.add(labelName.stringValue());
    }
    return names;
  }

  /** A colour: six hex digits, perhaps after a {@code #}; kept without it, in lower case. */
  private static String color(JsonNode body) {
    String color = string(body, "color");
    if (color == null) {
      return null;
    }
    if (!COLOR.matcher(color).matches()) {
      throw ApiException.validationFailed(FieldError.invalid(LABEL, "color"));
    }
    return color.substring(color.length() - 6).toLowerCase(java.util.Locale.ROOT);
  }

  /** GitHub's limit: 100 characters. */
  private static String description(JsonNode body) {
    String description = string(body, "description");
    if (description != null && description.length() > 100) {
      throw ApiException.validationFailed(FieldError.invalid(LABEL, "description"));
    }
    return description;
  }

  private static void requireObject(JsonNode body) {
    if (body == null || !body.isObject()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Problems parsing JSON");
    }
  }

  private static String string(JsonNode body, String field) {
    JsonNode node = body.path(field);
    if (node.isMissingNode() || node.isNull()) {
      return null;
    }
    if (!node.isString()) {
      throw ApiException.validationFailed(FieldError.invalid(LABEL, field));
    }
    return node.stringValue();
  }
}
