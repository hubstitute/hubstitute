package eu.vnagy.hubstitute.core.pull;

import eu.vnagy.hubstitute.core.issue.IssueState;
import eu.vnagy.hubstitute.core.repo.Repo;
import io.ebean.Database;
import io.ebean.ExpressionList;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@org.springframework.stereotype.Repository
public class PullRequestRepository {

  private final Database database;

  public PullRequestRepository(Database database) {
    this.database = database;
  }

  /**
   * What {@code GET /repos/{owner}/{repo}/pulls} filters on.
   *
   * @param state {@code null} for all
   * @param headRef {@code null} for any
   * @param baseRef {@code null} for any
   * @param createdBefore {@code null}, or only those created before
   * @param updatedSince {@code null}, or only those updated since
   * @param sort {@code created}, {@code updated} or {@code comments}
   */
  public record Filter(
      IssueState state,
      String headRef,
      String baseRef,
      Instant createdBefore,
      Instant updatedSince,
      String sort,
      boolean ascending) {}

  public Optional<PullRequest> find(Repo repo, int number) {
    return database
        .find(PullRequest.class)
        .fetch("issue")
        .where()
        .eq("issue.repository", repo)
        .eq("issue.number", number)
        .findOneOrEmpty();
  }

  /** The repository's pull requests that pass the filter, sorted; ties go by number. */
  public List<PullRequest> list(Repo repo, Filter filter) {
    ExpressionList<PullRequest> query =
        database.find(PullRequest.class).fetch("issue").where().eq("issue.repository", repo);
    if (filter.state() != null) {
      query.eq("issue.state", filter.state());
    }
    if (filter.headRef() != null) {
      query.eq("headRef", filter.headRef());
    }
    if (filter.baseRef() != null) {
      query.eq("baseRef", filter.baseRef());
    }
    if (filter.createdBefore() != null) {
      query.lt("issue.createdAt", filter.createdBefore());
    }
    if (filter.updatedSince() != null) {
      query.ge("issue.updatedAt", filter.updatedSince());
    }
    String direction = filter.ascending() ? " asc" : " desc";
    String property =
        switch (filter.sort()) {
          case "updated" -> "issue.updatedAt";
          case "comments" -> "issue.commentCount";
          default -> "issue.createdAt";
        };
    return query.orderBy(property + direction + ", issue.number" + direction).findList();
  }

  /** An open pull request from {@code head} into {@code base}, other than {@code except}. */
  public Optional<PullRequest> findOpen(Repo repo, String head, String base, PullRequest except) {
    ExpressionList<PullRequest> query =
        database
            .find(PullRequest.class)
            .where()
            .eq("issue.repository", repo)
            .eq("issue.state", IssueState.OPEN)
            .eq("headRef", head)
            .eq("baseRef", base);
    if (except != null) {
      query.ne("id", except.getId());
    }
    return query.setMaxRows(1).findOneOrEmpty();
  }

  /** The repository's open pull requests from or into the branch. */
  public List<PullRequest> openWith(Repo repo, String branch) {
    return database
        .find(PullRequest.class)
        .fetch("issue")
        .where()
        .eq("issue.repository", repo)
        .eq("issue.state", IssueState.OPEN)
        .or()
        .eq("headRef", branch)
        .eq("baseRef", branch)
        .endOr()
        .orderBy("id")
        .findList();
  }

  /** Whether an open pull request other than {@code except} goes into {@code base}. */
  public boolean anyOpenInto(Repo repo, String base, PullRequest except) {
    return database
        .find(PullRequest.class)
        .where()
        .eq("issue.repository", repo)
        .eq("issue.state", IssueState.OPEN)
        .eq("baseRef", base)
        .ne("id", except.getId())
        .exists();
  }

  public void save(PullRequest pullRequest) {
    database.save(pullRequest);
  }
}
