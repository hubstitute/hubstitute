package eu.vnagy.hubstitute.core.issue;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.account.AccountRepository;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.issue.IssueRepository.AssigneeFilter;
import eu.vnagy.hubstitute.core.pull.PullRequests;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.RepoPermission;
import eu.vnagy.hubstitute.core.repo.RepoRepository;
import eu.vnagy.hubstitute.core.repo.Repos;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Issues and their comments (DESIGN.md §5, "Issues (v1)").
 *
 * <p>Anyone who may read a repository may read its issues. Anyone authenticated who may read it may
 * open issues and comment. The author of an issue or comment may change it, and so may everyone
 * with push access. Only those with push access set assignees: from others, assignees are silently
 * dropped, as GitHub documents. Archived repositories are read-only. A repository with issues
 * turned off answers {@code 410 Gone}.
 */
@Service
public class Issues {

  private static final String COMMENT = "IssueComment";

  private final Repos repos;
  private final RepoRepository repoRows;
  private final IssueRepository issues;
  private final AccountRepository accounts;
  private final PullRequests pullRequests;
  private final LabelRepository labels;
  private final ApplicationEventPublisher events;

  public Issues(
      Repos repos,
      RepoRepository repoRows,
      IssueRepository issues,
      AccountRepository accounts,
      PullRequests pullRequests,
      LabelRepository labels,
      ApplicationEventPublisher events) {
    this.repos = repos;
    this.repoRows = repoRows;
    this.issues = issues;
    this.accounts = accounts;
    this.pullRequests = pullRequests;
    this.labels = labels;
    this.events = events;
  }

  /**
   * What {@code GET …/issues} asks for, as given. {@code null} where a parameter is absent.
   *
   * @param labels {@code labels}: comma-separated names, all of which an issue must have
   */
  public record ListQuery(
      String state,
      String milestone,
      String assignee,
      String type,
      String creator,
      String mentioned,
      String labels,
      String issueFieldValues,
      String sort,
      String direction,
      String since) {}

  /** {@code issues/list-for-repo} (DESIGN.md §5 has the filters). */
  @Transactional(readOnly = true)
  public List<Issue> list(String owner, String name, AuthenticatedAccount caller, ListQuery q) {
    Repo repo = readable(owner, name, caller).repo();
    IssueState state =
        switch (q.state() == null ? "open" : q.state()) {
          case "open" -> IssueState.OPEN;
          case "closed" -> IssueState.CLOSED;
          case "all" -> null;
          default -> throw IssueRequest.invalid("state");
        };
    String sort = oneOf(q.sort(), "created", "sort", "created", "updated", "comments");
    boolean ascending = "asc".equals(oneOf(q.direction(), "desc", "direction", "asc", "desc"));
    Instant since = since(q.since());
    // Nothing has a milestone, a type or a field value: such filters match nothing.
    if (matchesNothing(q.milestone()) || matchesNothing(q.type())) {
      return List.of();
    }
    if (q.issueFieldValues() != null && !q.issueFieldValues().isBlank()) {
      return List.of();
    }
    Set<String> labelled =
        q.labels() == null
            ? Set.of()
            : java.util.Arrays.stream(q.labels().split(","))
                .map(String::strip)
                .filter(label -> !label.isEmpty())
                .map(Label::key)
                .collect(Collectors.toSet());
    Optional<Account> creator = Optional.empty();
    if (q.creator() != null) {
      creator = accounts.findUser(q.creator());
      if (creator.isEmpty()) {
        return List.of();
      }
    }
    AssigneeFilter assignee;
    if (q.assignee() == null) {
      assignee = new AssigneeFilter.Anyone();
    } else if (q.assignee().equals("none")) {
      assignee = new AssigneeFilter.Unassigned();
    } else if (q.assignee().equals("*")) {
      assignee = new AssigneeFilter.Assigned();
    } else {
      Optional<Account> account = accounts.findUser(q.assignee());
      if (account.isEmpty()) {
        return List.of();
      }
      assignee = new AssigneeFilter.AssignedTo(account.get());
    }
    List<Issue> found =
        issues.list(
            repo,
            new IssueRepository.Filter(
                state, creator.orElse(null), assignee, since, sort, ascending));
    if (!labelled.isEmpty()) {
      found =
          found.stream()
              .filter(issue ->
                  issue.getLabels().stream()
                      .map(Label::getNameKey)
                      .collect(Collectors.toSet())
                      .containsAll(labelled))
              .toList();
    }
    if (q.mentioned() == null) {
      return found;
    }
    Pattern mention = mention(q.mentioned());
    return found.stream()
        .filter(issue ->
            mentions(mention, issue.getBody())
                || issues.commentBodies(issue).stream().anyMatch(b -> mentions(mention, b)))
        .toList();
  }

  /** {@code issues/get} */
  @Transactional(readOnly = true)
  public Issue get(String owner, String name, String number, AuthenticatedAccount caller) {
    return issue(readable(owner, name, caller).repo(), number);
  }

  /** {@code issues/create} */
  @Transactional
  public Issue create(String owner, String name, AuthenticatedAccount caller, IssueRequest req) {
    Repos.Visible visible = participating(owner, name, caller);
    Repo repo = visible.repo();
    List<Account> assignees = List.of();
    List<Label> labelled = List.of();
    if (canTriage(visible)) {
      refuseUnmodelled(req);
      if (req.assignees() != null) {
        assignees = assignable(repo, req.assignees());
      }
      if (req.labels() != null) {
        labelled = labels.findOrCreate(repo, req.labels());
      }
    }
    if (req.parentIssue()) {
      throw ApiException.validationFailed(
          FieldError.custom(
              IssueRequest.RESOURCE, "parent_issue_id", "hubstitute has no sub-issues"));
    }
    Issue issue = new Issue(repo, repoRows.nextIssueNumber(repo.getId()), account(caller));
    issue.setTitle(req.title());
    issue.setBody(req.body().value());
    issue.setAssignees(assignees);
    issues.save(issue);
    issueActivity("opened", issue, Map.of(), caller);
    relabel(issue, labelled, caller);
    return issue;
  }

  /**
   * {@code issues/update}: for the issue's author and everyone with push access. Closing records
   * who closed it and why ({@code completed} unless said otherwise); reopening is {@code reopened}.
   * {@code state_reason} counts only when the state changes, as GitHub documents.
   */
  @Transactional
  public Issue update(
      String owner, String name, String number, AuthenticatedAccount caller, IssueRequest req) {
    Repos.Visible visible = participating(owner, name, caller);
    Issue issue = issue(visible.repo(), number);
    boolean triage = canTriage(visible);
    if (!triage && issue.getUser().getId() != caller.id()) {
      throw ApiException.forbidden("Must have push access to Repository.");
    }
    Map<String, String> changes = new LinkedHashMap<>();
    if (req.title() != null && !req.title().equals(issue.getTitle())) {
      changes.put("title", issue.getTitle());
      issue.setTitle(req.title());
    }
    if (req.body().changes() && !Objects.equals(req.body().value(), issue.getBody())) {
      changes.put("body", issue.getBody());
      issue.setBody(req.body().value());
    }
    IssueState wasState = issue.getState();
    boolean pullRequestStateChanged = false;
    if (req.state() != null && req.state() != issue.getState()) {
      if (issue.getPullRequest() != null) {
        // A pull request has no state_reason.
        pullRequests.changingState(issue.getPullRequest(), req.state());
        issue.setState(req.state(), null, account(caller), Instant.now());
        pullRequestStateChanged = true;
      } else {
        issue.setState(req.state(), stateReason(req), account(caller), Instant.now());
      }
    }
    boolean assigneesChanged = false;
    List<Label> labelled = null;
    if (triage) {
      refuseUnmodelled(req);
      if (req.assignees() != null) {
        List<Account> assignees = assignable(visible.repo(), req.assignees());
        assigneesChanged = !ids(assignees).equals(ids(issue.getAssignees()));
        issue.setAssignees(assignees);
      }
      if (req.labels() != null) {
        labelled = labels.findOrCreate(visible.repo(), req.labels());
      }
    }
    if (assigneesChanged) {
      issues.saveTouched(issue);
    } else {
      issues.save(issue);
    }
    if (!changes.isEmpty()) {
      issueActivity("edited", issue, changes, caller);
    }
    if (pullRequestStateChanged) {
      pullRequests.stateChanged(issue.getPullRequest(), caller);
    }
    if (issue.getState() != wasState) {
      issueActivity(
          issue.getState() == IssueState.CLOSED ? "closed" : "reopened", issue, Map.of(), caller);
    }
    if (labelled != null) {
      relabel(issue, labelled, caller);
    }
    return issue;
  }

  /**
   * Gives the issue these labels, instead of those it has: a {@code labeled} event for each one
   * added, an {@code unlabeled} one for each one removed. A change counts as an update of the
   * issue.
   */
  void relabel(Issue issue, List<Label> labelled, AuthenticatedAccount caller) {
    List<Label> had = issue.getLabels();
    Set<Long> before = had.stream().map(Label::getId).collect(Collectors.toSet());
    Set<Long> after = labelled.stream().map(Label::getId).collect(Collectors.toSet());
    if (before.equals(after)) {
      return;
    }
    issue.setLabels(labelled);
    issues.saveTouched(issue);
    for (Label label : labelled.stream().sorted(Label.BY_NAME).toList()) {
      if (!before.contains(label.getId())) {
        labelActivity("labeled", issue, label, caller);
      }
    }
    for (Label label : had) {
      if (!after.contains(label.getId())) {
        labelActivity("unlabeled", issue, label, caller);
      }
    }
  }

  private void labelActivity(String action, Issue issue, Label label, AuthenticatedAccount caller) {
    if (issue.getPullRequest() == null) {
      events.publishEvent(
          new IssueActivity(IssueActivity.ISSUES, action, issue, null, label, Map.of(), caller));
    }
  }

  /**
   * An {@code issues} event; not for pull requests, whose changes are {@code pull_request} events.
   */
  private void issueActivity(
      String action, Issue issue, Map<String, String> changes, AuthenticatedAccount caller) {
    if (issue.getPullRequest() == null) {
      events.publishEvent(
          new IssueActivity(IssueActivity.ISSUES, action, issue, null, null, changes, caller));
    }
  }

  /** An {@code issue_comment} event: on issues and pull requests alike. */
  private void commentActivity(
      String action,
      IssueComment comment,
      Map<String, String> changes,
      AuthenticatedAccount caller) {
    events.publishEvent(
        new IssueActivity(
            IssueActivity.ISSUE_COMMENT,
            action,
            comment.getIssue(),
            comment,
            null,
            changes,
            caller));
  }

  /** {@code issues/list-comments}: oldest first. */
  @Transactional(readOnly = true)
  public List<IssueComment> comments(
      String owner, String name, String number, AuthenticatedAccount caller, String since) {
    Instant from = since(since);
    return issues.comments(issue(readable(owner, name, caller).repo(), number), from);
  }

  /**
   * {@code issues/list-comments-for-repo}: by creation unless {@code sort} says otherwise. {@code
   * direction} counts only with {@code sort}, as GitHub documents; otherwise oldest first.
   */
  @Transactional(readOnly = true)
  public List<IssueComment> repoComments(
      String owner,
      String name,
      AuthenticatedAccount caller,
      String sort,
      String direction,
      String since) {
    Repo repo = readable(owner, name, caller).repo();
    String by = oneOf(sort, "created", "sort", "created", "updated");
    String order = oneOf(direction, "asc", "direction", "asc", "desc");
    boolean ascending = sort == null || order.equals("asc");
    return issues.comments(repo, by, ascending, since(since));
  }

  /** {@code issues/get-comment} */
  @Transactional(readOnly = true)
  public IssueComment comment(String owner, String name, String id, AuthenticatedAccount caller) {
    return comment(readable(owner, name, caller).repo(), id);
  }

  /** {@code issues/create-comment} */
  @Transactional
  public IssueComment createComment(
      String owner, String name, String number, AuthenticatedAccount caller, String body) {
    Repos.Visible visible = participating(owner, name, caller);
    Issue issue = issue(visible.repo(), number);
    IssueComment comment = new IssueComment(issue, account(caller), body);
    issues.save(comment);
    issues.commentAdded(issue, comment.getCreatedAt());
    commentActivity("created", comment, Map.of(), caller);
    return comment;
  }

  /** {@code issues/update-comment}: for its author and everyone with push access. */
  @Transactional
  public IssueComment updateComment(
      String owner, String name, String id, AuthenticatedAccount caller, String body) {
    Repos.Visible visible = participating(owner, name, caller);
    IssueComment comment = changeableComment(visible, id, caller);
    String was = comment.getBody();
    comment.setBody(body);
    issues.save(comment);
    if (!body.equals(was)) {
      commentActivity("edited", comment, Map.of("body", was), caller);
    }
    return comment;
  }

  /** {@code issues/delete-comment}: for its author and everyone with push access. */
  @Transactional
  public void deleteComment(String owner, String name, String id, AuthenticatedAccount caller) {
    Repos.Visible visible = participating(owner, name, caller);
    IssueComment comment = changeableComment(visible, id, caller);
    issues.delete(comment);
    issues.commentDeleted(comment.getIssue(), Instant.now());
    commentActivity("deleted", comment, Map.of(), caller);
  }

  /** A comment's body: required, not blank, at most 65536 characters. */
  public static String commentBody(JsonNode request) {
    if (request == null || !request.isObject()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Problems parsing JSON");
    }
    if (!request.has("body") || request.get("body").isNull()) {
      throw ApiException.validationFailed(FieldError.missing(COMMENT, "body"));
    }
    String body = IssueRequest.body(request, COMMENT, "body");
    if (body.isBlank()) {
      throw ApiException.validationFailed(FieldError.missing(COMMENT, "body"));
    }
    return body;
  }

  private IssueComment changeableComment(
      Repos.Visible visible, String id, AuthenticatedAccount caller) {
    IssueComment comment = comment(visible.repo(), id);
    if (!canTriage(visible) && comment.getUser().getId() != caller.id()) {
      throw ApiException.forbidden("Must have push access to Repository.");
    }
    return comment;
  }

  /** A repository the caller may read, with issues turned on. */
  Repos.Visible readable(String owner, String name, AuthenticatedAccount caller) {
    Repos.Visible visible = repos.get(owner, name, caller);
    if (!visible.repo().isHasIssues()) {
      throw new ApiException(HttpStatus.GONE, "Issues are disabled for this repo");
    }
    return visible;
  }

  /** The same, where the caller opens or changes something: authenticated, not archived. */
  Repos.Visible participating(String owner, String name, AuthenticatedAccount caller) {
    Repos.Visible visible = readable(owner, name, caller);
    if (caller == null) {
      throw ApiException.requiresAuthentication();
    }
    if (visible.repo().isArchived()) {
      throw ApiException.forbidden("Repository was archived so is read-only.");
    }
    return visible;
  }

  /** Those with push access triage: hubstitute has no separate triage role (DESIGN.md §5). */
  static boolean canTriage(Repos.Visible visible) {
    return visible.permission().atLeast(RepoPermission.WRITE);
  }

  Issue issue(Repo repo, String number) {
    return parseNumber(number)
        .flatMap(n -> issues.find(repo, n))
        .orElseThrow(ApiException::notFound);
  }

  private IssueComment comment(Repo repo, String id) {
    try {
      return issues.findComment(repo, Long.parseLong(id)).orElseThrow(ApiException::notFound);
    } catch (NumberFormatException e) {
      throw ApiException.notFound();
    }
  }

  private static Optional<Integer> parseNumber(String number) {
    try {
      return Optional.of(Integer.parseInt(number));
    } catch (NumberFormatException e) {
      return Optional.empty();
    }
  }

  private Account account(AuthenticatedAccount caller) {
    return accounts.findById(caller.id()).orElseThrow(ApiException::requiresAuthentication);
  }

  /**
   * hubstitute has no milestones or issue types yet (DESIGN.md §13): none can be found, so asking
   * for one is refused, where GitHub would refuse an unknown one.
   */
  private static void refuseUnmodelled(IssueRequest req) {
    if (req.milestone()) {
      throw IssueRequest.invalid("milestone");
    }
    if (req.type()) {
      throw IssueRequest.invalid("type");
    }
  }

  /**
   * The users these logins name, once each. Each must have push access to the repository, as only
   * they can be assigned on GitHub; otherwise the request is invalid.
   */
  private List<Account> assignable(Repo repo, List<String> logins) {
    Map<Long, Account> assignees = new LinkedHashMap<>();
    for (String login : logins) {
      Account user = accounts.findUser(login).orElseThrow(() -> IssueRequest.invalid("assignees"));
      AuthenticatedAccount asUser =
          new AuthenticatedAccount(user.getId(), user.getLogin(), user.isSiteAdmin());
      if (!repos.permission(repo, asUser).atLeast(RepoPermission.WRITE)) {
        throw IssueRequest.invalid("assignees");
      }
      assignees.putIfAbsent(user.getId(), user);
    }
    return new ArrayList<>(assignees.values());
  }

  private static String stateReason(IssueRequest req) {
    String reason = req.stateReason();
    if (req.state() == IssueState.OPEN) {
      if (reason != null && !reason.equals("reopened")) {
        throw IssueRequest.invalid("state_reason");
      }
      return "reopened";
    }
    if ("reopened".equals(reason)) {
      throw IssueRequest.invalid("state_reason");
    }
    return reason == null ? "completed" : reason;
  }

  private static Set<Long> ids(List<Account> accounts) {
    return accounts.stream().map(Account::getId).collect(Collectors.toSet());
  }

  /** A query parameter that must be one of some values; absent, the default. */
  private static String oneOf(String value, String fallback, String field, String... allowed) {
    if (value == null) {
      return fallback;
    }
    if (!List.of(allowed).contains(value)) {
      throw IssueRequest.invalid(field);
    }
    return value;
  }

  /** {@code since}: an ISO 8601 timestamp, e.g. {@code 2026-01-01T00:00:00Z}. */
  private static Instant since(String since) {
    if (since == null) {
      return null;
    }
    try {
      return OffsetDateTime.parse(since).toInstant();
    } catch (DateTimeParseException e) {
      throw IssueRequest.invalid("since");
    }
  }

  /** A milestone or type filter that asks for issues that have one: nothing has. */
  private static boolean matchesNothing(String filter) {
    return filter != null && !filter.equals("none");
  }

  /** {@code @login}, not inside a word or an email address, case-insensitively. */
  private static Pattern mention(String login) {
    return Pattern.compile(
        "(?<![\\w@.-])@" + Pattern.quote(login.toLowerCase(Locale.ROOT)) + "(?![\\w-])",
        Pattern.CASE_INSENSITIVE);
  }

  private static boolean mentions(Pattern mention, String text) {
    return text != null && mention.matcher(text).find();
  }
}
