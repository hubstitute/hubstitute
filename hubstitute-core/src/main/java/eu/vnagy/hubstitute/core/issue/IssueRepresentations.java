package eu.vnagy.hubstitute.core.issue;

import static eu.vnagy.hubstitute.core.account.UserRepresentations.timestamp;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.account.UserRepresentations;
import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.api.NodeIds;
import eu.vnagy.hubstitute.core.github.model.AuthorAssociation;
import eu.vnagy.hubstitute.core.github.model.IssuePullRequest;
import eu.vnagy.hubstitute.core.github.model.IssuesUpdate200Response;
import eu.vnagy.hubstitute.core.github.model.ReactionRollup;
import eu.vnagy.hubstitute.core.org.MembershipRepository;
import eu.vnagy.hubstitute.core.pull.PullRequest;
import eu.vnagy.hubstitute.core.repo.Repo;
import java.net.URI;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Turns issues and comments into GitHub's representations.
 *
 * <p>What hubstitute doesn't model is constant: no milestones, types, reactions, locks, sub-issues
 * or pinned comments. Assignees come sorted by login. {@code author_association} is {@code OWNER}
 * for the repository's owner, {@code MEMBER} for members of the organisation that owns it, {@code
 * NONE} for everyone else: hubstitute has no collaborators and doesn't track contributors yet.
 */
@Component
public class IssueRepresentations {

  private final ApiUrls urls;
  private final UserRepresentations users;
  private final MembershipRepository memberships;

  public IssueRepresentations(
      ApiUrls urls, UserRepresentations users, MembershipRepository memberships) {
    this.urls = urls;
    this.users = users;
    this.memberships = memberships;
  }

  public eu.vnagy.hubstitute.core.github.model.Issue issue(Issue issue) {
    Repo repo = issue.getRepository();
    String api = "/repos/" + repo.getFullName();
    String self = api + "/issues/" + issue.getNumber();
    return new eu.vnagy.hubstitute.core.github.model.Issue(
        issue.getId(),
        NodeIds.of("Issue", issue.getId()),
        urls.apiUri(self),
        urls.apiUri(api),
        urls.api(self + "/labels{/name}"),
        urls.apiUri(self + "/comments"),
        urls.apiUri(self + "/events"),
        htmlUrl(issue),
        issue.getNumber(),
        issue.getState().gitHubName(),
        null,
        issue.getStateReason() == null
            ? null
            : eu.vnagy.hubstitute.core.github.model.Issue.StateReasonEnum.fromValue(
                issue.getStateReason()),
        issue.getTitle(),
        issue.getBody(),
        users.simpleUser(issue.getUser()),
        labels(issue),
        assignees(issue),
        null,
        false,
        null,
        issue.getCommentCount(),
        pullRequest(issue),
        issue.getClosedAt() == null ? null : timestamp(issue.getClosedAt()),
        timestamp(issue.getCreatedAt()),
        timestamp(issue.getUpdatedAt()),
        issue.getPullRequest() == null ? null : issue.getPullRequest().isDraft(),
        issue.getClosedBy() == null ? null : users.simpleUser(issue.getClosedBy()),
        null,
        null,
        urls.apiUri(self + "/timeline"),
        null,
        null,
        null,
        authorAssociation(repo, issue.getUser()),
        reactions(self),
        null,
        null,
        null,
        null,
        null);
  }

  /** A label, as {@code issues/get-label} has it. */
  public eu.vnagy.hubstitute.core.github.model.Label label(Label label) {
    return new eu.vnagy.hubstitute.core.github.model.Label(
        label.getId(),
        NodeIds.of("Label", label.getId()),
        labelUrl(label),
        label.getName(),
        label.getDescription(),
        label.getColor(),
        false,
        null,
        null);
  }

  /** {@code labels} of an issue: sorted by name. */
  public List<eu.vnagy.hubstitute.core.github.model.IssueLabelsInner> labels(Issue issue) {
    return issue.getLabels().stream()
        .<eu.vnagy.hubstitute.core.github.model.IssueLabelsInner>map(label ->
            new eu.vnagy.hubstitute.core.github.model.IssueLabelsInnerOneOf(
                label.getId(),
                NodeIds.of("Label", label.getId()),
                labelUrl(label),
                label.getName(),
                label.getDescription(),
                label.getColor(),
                false,
                null))
        .toList();
  }

  public URI labelUrl(Label label) {
    return urls.apiUri(
        "/repos/"
            + label.getRepository().getFullName()
            + "/labels/"
            + ApiUrls.encode(label.getName()));
  }

  /** The answer to {@code PATCH …/issues/{number}}: the issue, as its description has it. */
  public IssuesUpdate200Response updated(Issue issue) {
    var i = issue(issue);
    return new IssuesUpdate200Response(
        i.id(),
        i.nodeId(),
        i.url(),
        i.repositoryUrl(),
        i.labelsUrl(),
        i.commentsUrl(),
        i.eventsUrl(),
        i.htmlUrl(),
        i.number(),
        i.state(),
        null,
        i.stateReason() == null
            ? null
            : IssuesUpdate200Response.StateReasonEnum.fromValue(i.stateReason().getValue()),
        i.title(),
        i.body(),
        i.user(),
        i.labels(),
        i.assignees(),
        i.milestone(),
        i.locked(),
        i.activeLockReason(),
        i.comments(),
        i.pullRequest(),
        i.closedAt(),
        i.createdAt(),
        i.updatedAt(),
        i.draft(),
        i.closedBy(),
        i.bodyHtml(),
        i.bodyText(),
        i.timelineUrl(),
        i.type(),
        i.repository(),
        i.performedViaGithubApp(),
        i.authorAssociation(),
        i.reactions(),
        i.subIssuesSummary(),
        i.parentIssueUrl(),
        i.pinnedComment(),
        i.issueDependenciesSummary(),
        i.issueFieldValues(),
        null);
  }

  public eu.vnagy.hubstitute.core.github.model.IssueComment comment(IssueComment comment) {
    Issue issue = comment.getIssue();
    Repo repo = issue.getRepository();
    String self = "/repos/" + repo.getFullName() + "/issues/comments/" + comment.getId();
    return new eu.vnagy.hubstitute.core.github.model.IssueComment(
        comment.getId(),
        NodeIds.of("IssueComment", comment.getId()),
        urls.apiUri(self),
        comment.getBody(),
        null,
        null,
        URI.create(htmlUrl(issue) + "#issuecomment-" + comment.getId()),
        users.simpleUser(comment.getUser()),
        timestamp(comment.getCreatedAt()),
        timestamp(comment.getUpdatedAt()),
        urls.apiUri("/repos/" + repo.getFullName() + "/issues/" + issue.getNumber()),
        authorAssociation(repo, comment.getUser()),
        null,
        reactions(self),
        null,
        null);
  }

  /** The issue's assignees, sorted by login. */
  public List<eu.vnagy.hubstitute.core.github.model.SimpleUser> assignees(Issue issue) {
    return issue.getAssignees().stream()
        .sorted(Comparator.comparing(Account::getLogin, String.CASE_INSENSITIVE_ORDER))
        .map(users::nonNullSimpleUser)
        .toList();
  }

  /** A pull request's issue links to it. */
  private IssuePullRequest pullRequest(Issue issue) {
    PullRequest pr = issue.getPullRequest();
    if (pr == null) {
      return null;
    }
    String html = htmlUrl(issue).toString();
    return new IssuePullRequest(
        pr.getMergedAt() == null ? null : timestamp(pr.getMergedAt()),
        URI.create(html + ".diff"),
        URI.create(html),
        URI.create(html + ".patch"),
        urls.apiUri(
            "/repos/" + issue.getRepository().getFullName() + "/pulls/" + issue.getNumber()));
  }

  /** {@code …/pull/{number}} for pull requests, as on GitHub, {@code …/issues/{number}} else. */
  private URI htmlUrl(Issue issue) {
    String kind = issue.getPullRequest() == null ? "/issues/" : "/pull/";
    return urls.htmlUri("/" + issue.getRepository().getFullName() + kind + issue.getNumber());
  }

  public AuthorAssociation authorAssociation(Repo repo, Account author) {
    Account owner = repo.getOwner();
    if (owner.getId().equals(author.getId())) {
      return AuthorAssociation.OWNER;
    }
    if (owner.isOrganization() && memberships.find(owner, author.getId()).isPresent()) {
      return AuthorAssociation.MEMBER;
    }
    return AuthorAssociation.NONE;
  }

  public ReactionRollup reactions(String self) {
    return new ReactionRollup(urls.apiUri(self + "/reactions"), 0, 0, 0, 0, 0, 0, 0, 0, 0);
  }
}
