package eu.vnagy.hubstitute.core.issue;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.repo.Repo;
import io.ebean.Database;
import io.ebean.ExpressionList;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@org.springframework.stereotype.Repository
public class IssueRepository {

  private final Database database;

  public IssueRepository(Database database) {
    this.database = database;
  }

  /** What {@code GET /repos/{owner}/{repo}/issues} can filter on in the database. */
  public record Filter(
      IssueState state,
      Account creator,
      AssigneeFilter assignee,
      Instant since,
      String sort,
      boolean ascending) {}

  /** No assignee filter, issues without any, issues with any, or with one in particular. */
  public sealed interface AssigneeFilter {
    record Anyone() implements AssigneeFilter {}

    record Unassigned() implements AssigneeFilter {}

    record Assigned() implements AssigneeFilter {}

    record AssignedTo(Account account) implements AssigneeFilter {}
  }

  public Optional<Issue> find(Repo repo, int number) {
    return database
        .find(Issue.class)
        .where()
        .eq("repository", repo)
        .eq("number", number)
        .findOneOrEmpty();
  }

  /** The repository's issues that pass the filter, sorted; ties go by number. */
  public List<Issue> list(Repo repo, Filter filter) {
    ExpressionList<Issue> query = database.find(Issue.class).where().eq("repository", repo);
    if (filter.state() != null) {
      query.eq("state", filter.state());
    }
    if (filter.creator() != null) {
      query.eq("user", filter.creator());
    }
    switch (filter.assignee()) {
      case AssigneeFilter.Anyone anyone -> {}
      case AssigneeFilter.Unassigned unassigned -> query.isEmpty("assignees");
      case AssigneeFilter.Assigned assigned -> query.isNotEmpty("assignees");
      case AssigneeFilter.AssignedTo to -> query.eq("assignees.id", to.account().getId());
    }
    if (filter.since() != null) {
      query.ge("updatedAt", filter.since());
    }
    String direction = filter.ascending() ? " asc" : " desc";
    String property =
        switch (filter.sort()) {
          case "updated" -> "updatedAt";
          case "comments" -> "commentCount";
          default -> "createdAt";
        };
    return query.orderBy(property + direction + ", number" + direction).findList();
  }

  /** GitHub's {@code open_issues_count}. */
  public int countOpen(Repo repo) {
    return database
        .find(Issue.class)
        .where()
        .eq("repository", repo)
        .eq("state", IssueState.OPEN)
        .findCount();
  }

  public void save(Issue issue) {
    database.save(issue);
  }

  /**
   * Saves an issue whose assignees changed, and nothing else perhaps: it still counts as an update
   * ({@code updated_at}), as on GitHub.
   */
  public void saveTouched(Issue issue) {
    database.markAsDirty(issue);
    database.save(issue);
  }

  /**
   * A new comment: one more in the count, and the issue counts as updated, as on GitHub. An update
   * query, so that it can't conflict with a concurrent change to the issue (see {@link Issue}).
   */
  public void commentAdded(Issue issue, Instant at) {
    changeCommentCount(issue, "commentCount = commentCount + 1", at);
  }

  public void commentDeleted(Issue issue, Instant at) {
    changeCommentCount(issue, "commentCount = commentCount - 1", at);
  }

  private void changeCommentCount(Issue issue, String change, Instant at) {
    database
        .update(Issue.class)
        .setRaw(change)
        .set("updatedAt", at)
        .where()
        .idEq(issue.getId())
        .update();
  }

  /** A comment on one of the repository's issues. */
  public Optional<IssueComment> findComment(Repo repo, long id) {
    return database
        .find(IssueComment.class)
        .fetch("issue")
        .where()
        .idEq(id)
        .eq("issue.repository", repo)
        .findOneOrEmpty();
  }

  /** An issue's comments, oldest first; with {@code since}, only those updated since. */
  public List<IssueComment> comments(Issue issue, Instant since) {
    ExpressionList<IssueComment> query =
        database.find(IssueComment.class).where().eq("issue", issue);
    if (since != null) {
      query.ge("updatedAt", since);
    }
    return query.orderBy("id").findList();
  }

  /** The comments on all of the repository's issues, sorted by creation or update. */
  public List<IssueComment> comments(Repo repo, String sort, boolean ascending, Instant since) {
    ExpressionList<IssueComment> query =
        database.find(IssueComment.class).fetch("issue").where().eq("issue.repository", repo);
    if (since != null) {
      query.ge("updatedAt", since);
    }
    String direction = ascending ? " asc" : " desc";
    String property = "updated".equals(sort) ? "updatedAt" : "createdAt";
    return query.orderBy(property + direction + ", id" + direction).findList();
  }

  /** The bodies of the issue's comments, e.g. to look for mentions. */
  public List<String> commentBodies(Issue issue) {
    return database
        .find(IssueComment.class)
        .select("body")
        .where()
        .eq("issue", issue)
        .findSingleAttributeList();
  }

  public void save(IssueComment comment) {
    database.save(comment);
  }

  public void delete(IssueComment comment) {
    database.delete(comment);
  }
}
