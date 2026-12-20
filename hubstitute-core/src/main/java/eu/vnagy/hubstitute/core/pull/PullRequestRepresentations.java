package eu.vnagy.hubstitute.core.pull;

import static eu.vnagy.hubstitute.core.account.UserRepresentations.timestamp;

import eu.vnagy.hubstitute.core.account.UserRepresentations;
import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.api.NodeIds;
import eu.vnagy.hubstitute.core.github.model.Link;
import eu.vnagy.hubstitute.core.github.model.PullRequestHead;
import eu.vnagy.hubstitute.core.github.model.PullRequestMergeResult;
import eu.vnagy.hubstitute.core.github.model.PullRequestSimple;
import eu.vnagy.hubstitute.core.github.model.PullRequestSimpleHead;
import eu.vnagy.hubstitute.core.github.model.PullRequestSimpleLinks;
import eu.vnagy.hubstitute.core.github.model.Repository;
import eu.vnagy.hubstitute.core.issue.Issue;
import eu.vnagy.hubstitute.core.issue.IssueRepresentations;
import eu.vnagy.hubstitute.core.issue.IssueState;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.RepoRepresentations;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Turns pull requests into GitHub's representations.
 *
 * <p>What hubstitute doesn't model is constant: no milestones, reviewers, review comments, locks,
 * auto-merge or stacks. {@code mergeable_state} is {@code clean}, {@code dirty} (conflicts), {@code
 * draft}, or {@code unknown} where {@code mergeable} is {@code null}: for closed pull requests, and
 * for open ones whose head or base branch is gone. The description has no {@code merge_commit_sha},
 * so it isn't served.
 */
@Component
public class PullRequestRepresentations {

  private final ApiUrls urls;
  private final UserRepresentations users;
  private final IssueRepresentations issues;
  private final RepoRepresentations repos;

  public PullRequestRepresentations(
      ApiUrls urls,
      UserRepresentations users,
      IssueRepresentations issues,
      RepoRepresentations repos) {
    this.urls = urls;
    this.users = users;
    this.issues = issues;
    this.repos = repos;
  }

  public eu.vnagy.hubstitute.core.github.model.PullRequest pullRequest(PullRequests.View view) {
    PullRequest pr = view.pullRequest();
    Issue issue = pr.getIssue();
    Repo repo = issue.getRepository();
    Repository repository = repository(view);
    Links links = links(view);
    var mergeability = view.mergeability();
    var stats = view.stats();
    return new eu.vnagy.hubstitute.core.github.model.PullRequest(
        links.self(),
        pr.getId(),
        NodeIds.of("PullRequest", pr.getId()),
        links.html(),
        URI.create(links.html() + ".diff"),
        URI.create(links.html() + ".patch"),
        links.issue(),
        links.commits(),
        links.reviewComments(),
        links.reviewComment(),
        links.comments(),
        links.statuses(),
        issue.getNumber(),
        eu.vnagy.hubstitute.core.github.model.PullRequest.StateEnum.fromValue(
            issue.getState().gitHubName()),
        false,
        issue.getTitle(),
        users.nonNullSimpleUser(issue.getUser()),
        issue.getBody(),
        issue.getLabels().stream()
            .map(label ->
                new eu.vnagy.hubstitute.core.github.model.PullRequestLabelsInner(
                    label.getId(),
                    NodeIds.of("Label", label.getId()),
                    issues.labelUrl(label).toString(),
                    label.getName(),
                    label.getDescription(),
                    label.getColor(),
                    false,
                    null))
            .toList(),
        null,
        null,
        timestamp(issue.getCreatedAt()),
        timestamp(issue.getUpdatedAt()),
        closedAt(issue),
        mergedAt(pr),
        issues.assignees(issue),
        List.of(),
        List.of(),
        new PullRequestHead(
            label(repo, pr.getHeadRef()),
            pr.getHeadRef(),
            repository,
            view.headSha(),
            users.nonNullSimpleUser(repo.getOwner())),
        new PullRequestHead(
            label(repo, pr.getBaseRef()),
            pr.getBaseRef(),
            repository,
            view.baseSha(),
            users.nonNullSimpleUser(repo.getOwner())),
        links.links(),
        issues.authorAssociation(repo, issue.getUser()),
        null,
        null,
        pr.isDraft(),
        pr.isMerged(),
        mergeability == null ? null : mergeability.mergeable(),
        mergeability == null ? null : mergeability.rebaseable(),
        mergeableState(view),
        pr.getMergedBy() == null ? null : users.simpleUser(pr.getMergedBy()),
        issue.getCommentCount(),
        0,
        pr.isMaintainerCanModify(),
        stats.commits(),
        stats.additions(),
        stats.deletions(),
        stats.changedFiles());
  }

  public PullRequestSimple simple(PullRequests.View view) {
    PullRequest pr = view.pullRequest();
    Issue issue = pr.getIssue();
    Repo repo = issue.getRepository();
    Repository repository = repository(view);
    Links links = links(view);
    return new PullRequestSimple(
        links.self(),
        pr.getId(),
        NodeIds.of("PullRequest", pr.getId()),
        links.html(),
        URI.create(links.html() + ".diff"),
        URI.create(links.html() + ".patch"),
        links.issue(),
        links.commits(),
        links.reviewComments(),
        links.reviewComment(),
        links.comments(),
        links.statuses(),
        issue.getNumber(),
        issue.getState().gitHubName(),
        false,
        issue.getTitle(),
        users.simpleUser(issue.getUser()),
        issue.getBody(),
        issue.getLabels().stream()
            .map(label ->
                new eu.vnagy.hubstitute.core.github.model.PullRequestSimpleLabelsInner(
                    label.getId(),
                    NodeIds.of("Label", label.getId()),
                    issues.labelUrl(label).toString(),
                    label.getName(),
                    // A string in pulls/list's description, not nullable.
                    label.getDescription() == null ? "" : label.getDescription(),
                    label.getColor(),
                    false,
                    null))
            .toList(),
        null,
        null,
        timestamp(issue.getCreatedAt()),
        timestamp(issue.getUpdatedAt()),
        closedAt(issue),
        mergedAt(pr),
        issues.assignees(issue),
        List.of(),
        List.of(),
        new PullRequestSimpleHead(
            label(repo, pr.getHeadRef()),
            pr.getHeadRef(),
            repository,
            view.headSha(),
            users.simpleUser(repo.getOwner())),
        new PullRequestSimpleHead(
            label(repo, pr.getBaseRef()),
            pr.getBaseRef(),
            repository,
            view.baseSha(),
            users.simpleUser(repo.getOwner())),
        links.links(),
        issues.authorAssociation(repo, issue.getUser()),
        null,
        null,
        pr.isDraft());
  }

  public PullRequestMergeResult merged(PullRequests.Merged merged) {
    return new PullRequestMergeResult(merged.sha(), true, "Pull Request successfully merged");
  }

  private static String mergeableState(PullRequests.View view) {
    if (view.mergeability() == null) {
      return "unknown";
    }
    if (!view.mergeability().mergeable()) {
      return "dirty";
    }
    return view.pullRequest().isDraft() ? "draft" : "clean";
  }

  private Repository repository(PullRequests.View view) {
    return repos.repository(view.visible(), view.defaultBranch(), view.authenticated());
  }

  private static String label(Repo repo, String ref) {
    return repo.getOwner().getLogin() + ":" + ref;
  }

  private static OffsetDateTime closedAt(Issue issue) {
    return issue.getState() == IssueState.CLOSED ? timestamp(issue.getClosedAt()) : null;
  }

  private static OffsetDateTime mergedAt(PullRequest pr) {
    return pr.getMergedAt() == null ? null : timestamp(pr.getMergedAt());
  }

  /** The URLs a pull request links to, also as its {@code _links}. */
  private record Links(
      URI self,
      URI html,
      URI issue,
      URI comments,
      URI reviewComments,
      String reviewComment,
      URI commits,
      URI statuses) {

    PullRequestSimpleLinks links() {
      return new PullRequestSimpleLinks(
          link(comments),
          link(commits),
          link(statuses),
          link(html),
          link(issue),
          link(reviewComments),
          new Link(reviewComment),
          link(self));
    }

    private static Link link(URI uri) {
      return new Link(uri.toString());
    }
  }

  private Links links(PullRequests.View view) {
    Issue issue = view.pullRequest().getIssue();
    String api = "/repos/" + issue.getRepository().getFullName();
    String self = api + "/pulls/" + issue.getNumber();
    return new Links(
        urls.apiUri(self),
        urls.htmlUri("/" + issue.getRepository().getFullName() + "/pull/" + issue.getNumber()),
        urls.apiUri(api + "/issues/" + issue.getNumber()),
        urls.apiUri(api + "/issues/" + issue.getNumber() + "/comments"),
        urls.apiUri(self + "/comments"),
        urls.api(api + "/pulls/comments{/number}"),
        urls.apiUri(self + "/commits"),
        urls.apiUri(api + "/statuses/" + view.headSha()));
  }
}
