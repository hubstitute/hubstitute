package eu.vnagy.hubstitute.core.repo;

import static eu.vnagy.hubstitute.core.account.UserRepresentations.timestamp;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.account.UserRepresentations;
import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.api.NodeIds;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.github.model.BranchProtection;
import eu.vnagy.hubstitute.core.github.model.BranchWithProtection;
import eu.vnagy.hubstitute.core.github.model.BranchWithProtectionLinks;
import eu.vnagy.hubstitute.core.github.model.Commit;
import eu.vnagy.hubstitute.core.github.model.CommitAuthor;
import eu.vnagy.hubstitute.core.github.model.CommitCommit;
import eu.vnagy.hubstitute.core.github.model.CommitCommitTree;
import eu.vnagy.hubstitute.core.github.model.CommitParentsInner;
import eu.vnagy.hubstitute.core.github.model.FullRepository;
import eu.vnagy.hubstitute.core.github.model.FullRepositoryPermissions;
import eu.vnagy.hubstitute.core.github.model.MinimalRepository;
import eu.vnagy.hubstitute.core.github.model.MinimalRepositoryPermissions;
import eu.vnagy.hubstitute.core.github.model.NullableGitUser;
import eu.vnagy.hubstitute.core.github.model.ProtectedBranchRequiredStatusCheck;
import eu.vnagy.hubstitute.core.github.model.Repository;
import eu.vnagy.hubstitute.core.github.model.RepositoryPermissions;
import eu.vnagy.hubstitute.core.github.model.ShortBranch;
import eu.vnagy.hubstitute.core.github.model.ShortBranchCommit;
import eu.vnagy.hubstitute.core.github.model.Tag;
import eu.vnagy.hubstitute.core.github.model.Verification;
import eu.vnagy.hubstitute.core.issue.IssueRepository;
import java.net.URI;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Turns repositories, branches and tags into GitHub's representations.
 *
 * <p>{@code open_issues_count} counts the open issues. What hubstitute doesn't model is constant:
 * no forks, stars, watchers, languages, licences, topics or Pages; {@code size} is 0. Branches are
 * never protected. Commits are never verified (hubstitute doesn't check signatures).
 */
@Component
public class RepoRepresentations {

  private final ApiUrls urls;
  private final UserRepresentations users;
  private final GitIdentities identities;
  private final IssueRepository issues;

  public RepoRepresentations(
      ApiUrls urls, UserRepresentations users, GitIdentities identities, IssueRepository issues) {
    this.urls = urls;
    this.users = users;
    this.identities = identities;
    this.issues = issues;
  }

  /**
   * {@code GET /repos/{owner}/{repo}} and friends.
   *
   * @param defaultBranch the branch {@code HEAD} names, read from git
   * @param authenticated whether the caller is authenticated: only they get {@code permissions}
   */
  public FullRepository full(Repos.Visible visible, String defaultBranch, boolean authenticated) {
    Repo repo = visible.repo();
    Account owner = repo.getOwner();
    String full = repo.getFullName();
    String api = "/repos/" + full;
    String host = urls.htmlUri("/").getHost();
    int openIssues = issues.countOpen(repo);
    return new FullRepository(
        repo.getId(),
        NodeIds.of("Repository", repo.getId()),
        repo.getName(),
        full,
        users.nonNullSimpleUser(owner),
        repo.isPrivate(),
        urls.htmlUri("/" + full),
        repo.getDescription(),
        false,
        urls.apiUri(api),
        urls.api(api + "/{archive_format}{/ref}"),
        urls.api(api + "/assignees{/user}"),
        urls.api(api + "/git/blobs{/sha}"),
        urls.api(api + "/branches{/branch}"),
        urls.api(api + "/collaborators{/collaborator}"),
        urls.api(api + "/comments{/number}"),
        urls.api(api + "/commits{/sha}"),
        urls.api(api + "/compare/{base}...{head}"),
        urls.api(api + "/contents/{+path}"),
        urls.apiUri(api + "/contributors"),
        urls.apiUri(api + "/deployments"),
        urls.apiUri(api + "/downloads"),
        urls.apiUri(api + "/events"),
        urls.apiUri(api + "/forks"),
        urls.api(api + "/git/commits{/sha}"),
        urls.api(api + "/git/refs{/sha}"),
        urls.api(api + "/git/tags{/sha}"),
        "git://" + host + "/" + full + ".git",
        urls.api(api + "/issues/comments{/number}"),
        urls.api(api + "/issues/events{/number}"),
        urls.api(api + "/issues{/number}"),
        urls.api(api + "/keys{/key_id}"),
        urls.api(api + "/labels{/name}"),
        urls.apiUri(api + "/languages"),
        urls.apiUri(api + "/merges"),
        urls.api(api + "/milestones{/number}"),
        urls.api(api + "/notifications{?since,all,participating}"),
        urls.api(api + "/pulls{/number}"),
        urls.api(api + "/releases{/id}"),
        "git@" + host + ":" + full + ".git",
        urls.apiUri(api + "/stargazers"),
        urls.api(api + "/statuses/{sha}"),
        urls.apiUri(api + "/subscribers"),
        urls.apiUri(api + "/subscription"),
        urls.apiUri(api + "/tags"),
        urls.apiUri(api + "/teams"),
        urls.api(api + "/git/trees{/sha}"),
        cloneUrl(repo),
        null,
        urls.apiUri(api + "/hooks"),
        urls.htmlUri("/" + full),
        repo.getHomepage() == null ? null : URI.create(repo.getHomepage()),
        null,
        0,
        0,
        0,
        0,
        defaultBranch,
        openIssues,
        repo.isTemplate(),
        List.of(),
        repo.isHasIssues(),
        repo.isHasProjects(),
        repo.isHasWiki(),
        false,
        repo.isHasDiscussions(),
        repo.isHasPullRequests(),
        FullRepository.PullRequestCreationPolicyEnum.fromValue(repo.getPullRequestCreationPolicy()),
        repo.isArchived(),
        false,
        repo.getVisibility().gitHubName(),
        timestamp(repo.getPushedAt()),
        timestamp(repo.getCreatedAt()),
        timestamp(repo.getUpdatedAt()),
        authenticated ? permissions(visible.permission()) : null,
        repo.isAllowRebaseMerge(),
        null,
        null,
        repo.isAllowSquashMerge(),
        repo.isAllowAutoMerge(),
        repo.isDeleteBranchOnMerge(),
        repo.isAllowMergeCommit(),
        repo.isAllowUpdateBranch(),
        FullRepository.SquashMergeCommitTitleEnum.fromValue(repo.getSquashMergeCommitTitle()),
        FullRepository.SquashMergeCommitMessageEnum.fromValue(repo.getSquashMergeCommitMessage()),
        FullRepository.MergeCommitTitleEnum.fromValue(repo.getMergeCommitTitle()),
        FullRepository.MergeCommitMessageEnum.fromValue(repo.getMergeCommitMessage()),
        repo.isAllowForking(),
        repo.isWebCommitSignoffRequired(),
        0,
        0,
        null,
        owner.isOrganization() ? users.simpleUser(owner) : null,
        null,
        null,
        0,
        null,
        openIssues,
        0,
        true,
        null,
        null,
        null);
  }

  /** Where to clone from over smart HTTP (DESIGN.md §7). */
  /**
   * The repository as GitHub's {@code repository} schema has it (e.g. a pull request's {@code
   * head.repo}): the same as {@link #full}, without what only the full representation has.
   */
  public Repository repository(Repos.Visible visible, String defaultBranch, boolean authenticated) {
    FullRepository f = full(visible, defaultBranch, authenticated);
    return new Repository(
        f.id(),
        f.nodeId(),
        f.name(),
        f.fullName(),
        f.license(),
        f.forks(),
        f.permissions() == null
            ? null
            : new RepositoryPermissions(
                f.permissions().admin(),
                f.permissions().pull(),
                f.permissions().triage(),
                f.permissions().push(),
                f.permissions().maintain()),
        f.owner(),
        f._private(),
        f.htmlUrl(),
        f.description(),
        f.fork(),
        f.url(),
        f.archiveUrl(),
        f.assigneesUrl(),
        f.blobsUrl(),
        f.branchesUrl(),
        f.collaboratorsUrl(),
        f.commentsUrl(),
        f.commitsUrl(),
        f.compareUrl(),
        f.contentsUrl(),
        f.contributorsUrl(),
        f.deploymentsUrl(),
        f.downloadsUrl(),
        f.eventsUrl(),
        f.forksUrl(),
        f.gitCommitsUrl(),
        f.gitRefsUrl(),
        f.gitTagsUrl(),
        f.gitUrl(),
        f.issueCommentUrl(),
        f.issueEventsUrl(),
        f.issuesUrl(),
        f.keysUrl(),
        f.labelsUrl(),
        f.languagesUrl(),
        f.mergesUrl(),
        f.milestonesUrl(),
        f.notificationsUrl(),
        f.pullsUrl(),
        f.releasesUrl(),
        f.sshUrl(),
        f.stargazersUrl(),
        f.statusesUrl(),
        f.subscribersUrl(),
        f.subscriptionUrl(),
        f.tagsUrl(),
        f.teamsUrl(),
        f.treesUrl(),
        f.cloneUrl(),
        f.mirrorUrl(),
        f.hooksUrl(),
        f.svnUrl(),
        f.homepage(),
        f.language(),
        f.forksCount(),
        f.stargazersCount(),
        f.watchersCount(),
        f.size(),
        f.defaultBranch(),
        f.openIssuesCount(),
        f.isTemplate(),
        f.topics(),
        f.hasIssues(),
        f.hasProjects(),
        f.hasWiki(),
        f.hasPages(),
        f.hasDiscussions(),
        f.hasPullRequests(),
        f.pullRequestCreationPolicy() == null
            ? null
            : Repository.PullRequestCreationPolicyEnum.fromValue(
                f.pullRequestCreationPolicy().getValue()),
        f.archived(),
        f.disabled(),
        f.visibility(),
        f.pushedAt(),
        f.createdAt(),
        f.updatedAt(),
        f.allowRebaseMerge(),
        f.tempCloneToken(),
        f.allowSquashMerge(),
        f.allowAutoMerge(),
        f.deleteBranchOnMerge(),
        f.allowUpdateBranch(),
        f.squashMergeCommitTitle() == null
            ? null
            : Repository.SquashMergeCommitTitleEnum.fromValue(
                f.squashMergeCommitTitle().getValue()),
        f.squashMergeCommitMessage() == null
            ? null
            : Repository.SquashMergeCommitMessageEnum.fromValue(
                f.squashMergeCommitMessage().getValue()),
        f.mergeCommitTitle() == null
            ? null
            : Repository.MergeCommitTitleEnum.fromValue(f.mergeCommitTitle().getValue()),
        f.mergeCommitMessage() == null
            ? null
            : Repository.MergeCommitMessageEnum.fromValue(f.mergeCommitMessage().getValue()),
        f.allowMergeCommit(),
        f.allowForking(),
        f.webCommitSignoffRequired(),
        f.openIssues(),
        f.watchers(),
        null,
        f.anonymousAccessEnabled(),
        null);
  }

  /**
   * The repository as GitHub's {@code minimal-repository} schema has it (e.g. a workflow run's).
   */
  public MinimalRepository minimal(
      Repos.Visible visible, String defaultBranch, boolean authenticated) {
    FullRepository f = full(visible, defaultBranch, authenticated);
    return new MinimalRepository(
        f.id(),
        f.nodeId(),
        f.name(),
        f.fullName(),
        f.owner(),
        f._private(),
        f.htmlUrl(),
        f.description(),
        f.fork(),
        f.url(),
        f.archiveUrl(),
        f.assigneesUrl(),
        f.blobsUrl(),
        f.branchesUrl(),
        f.collaboratorsUrl(),
        f.commentsUrl(),
        f.commitsUrl(),
        f.compareUrl(),
        f.contentsUrl(),
        f.contributorsUrl(),
        f.deploymentsUrl(),
        f.downloadsUrl(),
        f.eventsUrl(),
        f.forksUrl(),
        f.gitCommitsUrl(),
        f.gitRefsUrl(),
        f.gitTagsUrl(),
        f.gitUrl(),
        f.issueCommentUrl(),
        f.issueEventsUrl(),
        f.issuesUrl(),
        f.keysUrl(),
        f.labelsUrl(),
        f.languagesUrl(),
        f.mergesUrl(),
        f.milestonesUrl(),
        f.notificationsUrl(),
        f.pullsUrl(),
        f.releasesUrl(),
        f.sshUrl(),
        f.stargazersUrl(),
        f.statusesUrl(),
        f.subscribersUrl(),
        f.subscriptionUrl(),
        f.tagsUrl(),
        f.teamsUrl(),
        f.treesUrl(),
        f.cloneUrl(),
        f.mirrorUrl() == null ? null : f.mirrorUrl().toString(),
        f.hooksUrl(),
        f.svnUrl() == null ? null : f.svnUrl().toString(),
        f.homepage() == null ? null : f.homepage().toString(),
        f.language(),
        f.forksCount(),
        f.stargazersCount(),
        f.watchersCount(),
        f.size(),
        f.defaultBranch(),
        f.openIssuesCount(),
        f.isTemplate(),
        f.topics(),
        f.hasIssues(),
        f.hasProjects(),
        f.hasWiki(),
        f.hasPages(),
        f.hasDiscussions(),
        f.hasPullRequests(),
        f.pullRequestCreationPolicy() == null
            ? null
            : MinimalRepository.PullRequestCreationPolicyEnum.fromValue(
                f.pullRequestCreationPolicy().getValue()),
        f.archived(),
        f.disabled(),
        f.visibility(),
        f.pushedAt(),
        f.createdAt(),
        f.updatedAt(),
        f.permissions() == null
            ? null
            : new MinimalRepositoryPermissions(
                f.permissions().admin(),
                f.permissions().maintain(),
                f.permissions().push(),
                f.permissions().triage(),
                f.permissions().pull()),
        null,
        f.tempCloneToken(),
        f.deleteBranchOnMerge(),
        f.subscribersCount(),
        f.networkCount(),
        null,
        null,
        f.forks(),
        f.openIssues(),
        f.watchers(),
        f.allowForking(),
        f.webCommitSignoffRequired(),
        f.securityAndAnalysis(),
        f.customProperties());
  }

  public String cloneUrl(Repo repo) {
    return urls.api("/" + repo.getFullName() + ".git");
  }

  public ShortBranch shortBranch(Repo repo, GitStorage.Branch branch) {
    return new ShortBranch(branch.name(), commitReference(repo, branch.sha()), false, null, null);
  }

  public BranchWithProtection branch(
      Repo repo, GitStorage.Branch branch, GitStorage.Commit commit) {
    String path = "/repos/" + repo.getFullName() + "/branches/" + branch.name();
    return new BranchWithProtection(
        branch.name(),
        commit(repo, commit),
        new BranchWithProtectionLinks(
            urls.htmlUri("/" + repo.getFullName() + "/tree/" + branch.name()).toString(),
            urls.apiUri(path)),
        false,
        new BranchProtection(
            null,
            false,
            new ProtectedBranchRequiredStatusCheck(null, "off", List.of(), List.of(), null, null),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null),
        urls.apiUri(path + "/protection"),
        null,
        null);
  }

  public Tag tag(Repo repo, GitStorage.Tag tag) {
    String api = "/repos/" + repo.getFullName();
    return new Tag(
        tag.name(),
        commitReference(repo, tag.sha()),
        urls.apiUri(api + "/zipball/refs/tags/" + tag.name()),
        urls.apiUri(api + "/tarball/refs/tags/" + tag.name()),
        NodeIds.of("Ref", repo.getId() + ":refs/tags/" + tag.name()));
  }

  /**
   * A commit, as the REST API's commit endpoints show it. Authors and committers are GitHub users
   * when their email address belongs to one, as on GitHub.
   */
  public Commit commit(Repo repo, GitStorage.Commit commit) {
    String api = "/repos/" + repo.getFullName();
    String html = "/" + repo.getFullName();
    return new Commit(
        urls.apiUri(api + "/commits/" + commit.sha()),
        commit.sha(),
        NodeIds.of("Commit", repo.getId() + ":" + commit.sha()),
        urls.htmlUri(html + "/commit/" + commit.sha()),
        urls.apiUri(api + "/commits/" + commit.sha() + "/comments"),
        new CommitCommit(
            urls.apiUri(api + "/git/commits/" + commit.sha()),
            gitUser(commit.author()),
            gitUser(commit.committer()),
            commit.message(),
            0,
            new CommitCommitTree(
                commit.treeSha(), urls.apiUri(api + "/git/trees/" + commit.treeSha())),
            new Verification(false, verificationReason(commit), null, commit.signature(), null)),
        user(commit.author()),
        user(commit.committer()),
        commit.parents().stream()
            .map(parent ->
                new CommitParentsInner(
                    parent,
                    urls.apiUri(api + "/commits/" + parent),
                    urls.htmlUri(html + "/commit/" + parent)))
            .toList(),
        null,
        null);
  }

  /**
   * hubstitute verifies no signatures: unsigned commits are {@code unsigned}, signed ones signed
   * with a key nobody registered ({@code unknown_key}), as GitHub's reasons say.
   */
  public static String verificationReason(GitStorage.Commit commit) {
    return commit.signature() == null ? "unsigned" : "unknown_key";
  }

  private ShortBranchCommit commitReference(Repo repo, String sha) {
    return new ShortBranchCommit(
        sha, urls.apiUri("/repos/" + repo.getFullName() + "/commits/" + sha));
  }

  private CommitAuthor user(GitStorage.Person person) {
    return identities.user(person.email()).map(users::nonNullSimpleUser).orElse(null);
  }

  private static NullableGitUser gitUser(GitStorage.Person person) {
    return new NullableGitUser(person.name(), person.email(), timestamp(person.when()));
  }

  private static FullRepositoryPermissions permissions(RepoPermission permission) {
    boolean admin = permission.atLeast(RepoPermission.ADMIN);
    boolean push = permission.atLeast(RepoPermission.WRITE);
    return new FullRepositoryPermissions(admin, admin, push, push, true);
  }
}
