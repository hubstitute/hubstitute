package eu.vnagy.hubstitute.core.pull;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.account.AccountRepository;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.git.RefChange;
import eu.vnagy.hubstitute.core.git.RefsUpdated;
import eu.vnagy.hubstitute.core.issue.Issue;
import eu.vnagy.hubstitute.core.issue.IssueRepository;
import eu.vnagy.hubstitute.core.issue.IssueState;
import eu.vnagy.hubstitute.core.pull.PullRequestGit.Mergeability;
import eu.vnagy.hubstitute.core.pull.PullRequestGit.Method;
import eu.vnagy.hubstitute.core.pull.PullRequestGit.Stats;
import eu.vnagy.hubstitute.core.repo.GitIdentities;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.RepoPermission;
import eu.vnagy.hubstitute.core.repo.RepoRepository;
import eu.vnagy.hubstitute.core.repo.Repos;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.PersonIdent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Pull requests (DESIGN.md §5, "Pull requests (v1)").
 *
 * <p>Every pull request is an issue too, numbered from the same sequence. hubstitute has no forks,
 * so head and base are branches of the same repository; opening a pull request takes push access.
 * Its author and everyone with push access may change it; merging takes push access.
 */
@Service
public class PullRequests {

  private static final String NOT_MERGEABLE = "Pull Request is not mergeable";

  /** How long {@code sort=long-running} counts as long: GitHub's documented month. */
  private static final Duration MONTH = Duration.ofDays(30);

  private final Repos repos;
  private final RepoRepository repoRows;
  private final IssueRepository issues;
  private final PullRequestRepository pulls;
  private final AccountRepository accounts;
  private final GitIdentities identities;
  private final GitStorage storage;
  private final PullRequestGit git;
  private final ApplicationEventPublisher events;

  public PullRequests(
      Repos repos,
      RepoRepository repoRows,
      IssueRepository issues,
      PullRequestRepository pulls,
      AccountRepository accounts,
      GitIdentities identities,
      GitStorage storage,
      PullRequestGit git,
      ApplicationEventPublisher events) {
    this.repos = repos;
    this.repoRows = repoRows;
    this.issues = issues;
    this.pulls = pulls;
    this.accounts = accounts;
    this.identities = identities;
    this.storage = storage;
    this.git = git;
    this.events = events;
  }

  /**
   * A pull request with what its representation needs from git.
   *
   * @param headSha where the head points: the branch, or, if it's gone or the pull request is
   *     closed, where it pointed then
   * @param mergeability {@code null} where GitHub's is {@code null}: closed, or a branch is gone
   * @param stats {@code null} where the representation doesn't have them (in lists)
   */
  public record View(
      PullRequest pullRequest,
      Repos.Visible visible,
      String defaultBranch,
      boolean authenticated,
      String headSha,
      String baseSha,
      Mergeability mergeability,
      Stats stats) {}

  /** What {@code GET …/pulls} asks for, as given; {@code null} where absent. */
  public record ListQuery(String state, String head, String base, String sort, String direction) {}

  /** A merge's outcome: the new tip of the base branch. */
  public record Merged(String sha) {}

  /** {@code pulls/list}: no stats, as in GitHub's {@code pull-request-simple}. */
  @Transactional(readOnly = true)
  public List<View> list(String owner, String name, AuthenticatedAccount caller, ListQuery q) {
    Repos.Visible visible = repos.get(owner, name, caller);
    Repo repo = visible.repo();
    IssueState state =
        switch (q.state() == null ? "open" : q.state()) {
          case "open" -> IssueState.OPEN;
          case "closed" -> IssueState.CLOSED;
          case "all" -> null;
          default -> throw PullRequestRequest.invalid("state");
        };
    String sort = q.sort() == null ? "created" : q.sort();
    if (!List.of("created", "updated", "popularity", "long-running").contains(sort)) {
      throw PullRequestRequest.invalid("sort");
    }
    String direction =
        q.direction() == null ? (sort.equals("created") ? "desc" : "asc") : q.direction();
    if (!List.of("asc", "desc").contains(direction)) {
      throw PullRequestRequest.invalid("direction");
    }
    String headRef = null;
    if (q.head() != null) {
      int colon = q.head().indexOf(':');
      if (colon >= 0
          && !q.head().substring(0, colon).equalsIgnoreCase(repo.getOwner().getLogin())) {
        return List.of();
      }
      headRef = q.head().substring(colon + 1);
    }
    Instant now = Instant.now();
    boolean longRunning = sort.equals("long-running");
    List<PullRequest> found =
        pulls.list(
            repo,
            new PullRequestRepository.Filter(
                state,
                headRef,
                q.base(),
                longRunning ? now.minus(MONTH) : null,
                longRunning ? now.minus(MONTH) : null,
                switch (sort) {
                  case "updated" -> "updated";
                  case "popularity" -> "comments";
                  default -> "created";
                },
                direction.equals("asc")));
    String defaultBranch = storage.defaultBranch(repo.getId());
    return found.stream().map(pr -> view(visible, defaultBranch, caller, pr, false)).toList();
  }

  /** {@code pulls/get} */
  @Transactional(readOnly = true)
  public View get(String owner, String name, String number, AuthenticatedAccount caller) {
    Repos.Visible visible = repos.get(owner, name, caller);
    return view(visible, caller, pullRequest(visible.repo(), number));
  }

  /** {@code pulls/check-if-merged} */
  @Transactional(readOnly = true)
  public boolean merged(String owner, String name, String number, AuthenticatedAccount caller) {
    Repos.Visible visible = repos.get(owner, name, caller);
    return pullRequest(visible.repo(), number).isMerged();
  }

  /**
   * {@code pulls/create}: from a branch into another one of the same repository, which must have
   * commits the base hasn't. Only one pull request may be open for the same branches.
   */
  @Transactional
  public View create(
      String owner, String name, AuthenticatedAccount caller, PullRequestRequest req) {
    Repos.Visible visible = repos.requireWrite(owner, name, caller);
    Repo repo = visible.repo();
    String head = headBranch(repo, req);
    String baseSha =
        git.branch(repo.getId(), req.base()).orElseThrow(() -> PullRequestRequest.invalid("base"));
    String headSha =
        git.branch(repo.getId(), head).orElseThrow(() -> PullRequestRequest.invalid("head"));
    requireCommits(repo, req.base(), baseSha, head, headSha);
    requireNoOpen(repo, head, req.base(), null);
    Account author = account(caller);
    Issue issue;
    if (req.issue() != null) {
      issue =
          issues
              .find(repo, req.issue())
              .filter(i -> i.getPullRequest() == null && i.getState() == IssueState.OPEN)
              .orElseThrow(() -> PullRequestRequest.invalid("issue"));
    } else {
      issue = new Issue(repo, repoRows.nextIssueNumber(repo.getId()), author);
      issue.setTitle(req.title());
      issue.setBody(req.bodyValue());
      issues.save(issue);
    }
    PullRequest pr = new PullRequest(issue, head, req.base());
    pr.setShas(headSha, baseSha);
    pr.setDraft(Boolean.TRUE.equals(req.draft()));
    pr.setMaintainerCanModify(Boolean.TRUE.equals(req.maintainerCanModify()));
    pulls.save(pr);
    if (req.issue() != null) {
      issues.saveTouched(issue);
    }
    publish(pr, "opened", caller, null, null, Map.of(), refresh(repo, pr, headSha, baseSha));
    return view(visible, caller, pr);
  }

  /**
   * {@code pulls/update}: for the author and everyone with push access. Closing records where the
   * branches point; a merged pull request can't be reopened, nor one whose branches are gone.
   */
  @Transactional
  public View update(
      String owner,
      String name,
      String number,
      AuthenticatedAccount caller,
      PullRequestRequest req) {
    Repos.Visible visible = repos.get(owner, name, caller);
    if (caller == null) {
      throw ApiException.requiresAuthentication();
    }
    Repo repo = visible.repo();
    if (repo.isArchived()) {
      throw ApiException.forbidden("Repository was archived so is read-only.");
    }
    PullRequest pr = pullRequest(repo, number);
    Issue issue = pr.getIssue();
    if (!visible.permission().atLeast(RepoPermission.WRITE)
        && issue.getUser().getId() != caller.id()) {
      throw ApiException.forbidden("Must have push access to Repository.");
    }
    Map<String, String> changes = new LinkedHashMap<>();
    if (req.title() != null && !req.title().equals(issue.getTitle())) {
      changes.put("title", issue.getTitle());
      issue.setTitle(req.title());
    }
    if (req.body() && !java.util.Objects.equals(req.bodyValue(), issue.getBody())) {
      changes.put("body", issue.getBody() == null ? "" : issue.getBody());
      issue.setBody(req.bodyValue());
    }
    if (req.maintainerCanModify() != null) {
      pr.setMaintainerCanModify(req.maintainerCanModify());
    }
    if (req.base() != null && !req.base().equals(pr.getBaseRef())) {
      if (issue.getState() == IssueState.CLOSED) {
        throw PullRequestRequest.custom("Cannot change the base branch of a closed pull request.");
      }
      if (req.base().equals(pr.getHeadRef()) || git.branch(repo.getId(), req.base()).isEmpty()) {
        throw PullRequestRequest.invalid("base");
      }
      requireNoOpen(repo, pr.getHeadRef(), req.base(), pr);
      changes.put("base", pr.getBaseRef());
      pr.setBaseRef(req.base());
    }
    boolean stateChanged = req.state() != null && req.state() != issue.getState();
    if (stateChanged) {
      changingState(pr, req.state());
      issue.setState(req.state(), null, account(caller), Instant.now());
    }
    pulls.save(pr);
    issues.saveTouched(issue);
    if (!changes.isEmpty()) {
      publish(
          pr,
          "edited",
          caller,
          null,
          null,
          changes,
          changes.containsKey("base") ? refresh(pr) : mergeRef(pr));
    }
    if (stateChanged) {
      stateChanged(pr, caller);
    }
    return view(visible, caller, pr);
  }

  /**
   * {@code pulls/merge}: for those with push access, by one of the methods the repository allows.
   * With {@code sha}, only if the head is still there. The base branch moves by compare-and-swap.
   */
  @Transactional
  public Merged merge(
      String owner, String name, String number, AuthenticatedAccount caller, MergeRequest req) {
    Repos.Visible visible = repos.requireWrite(owner, name, caller);
    Repo repo = visible.repo();
    PullRequest pr = pullRequest(repo, number);
    Issue issue = pr.getIssue();
    if (issue.getState() == IssueState.CLOSED) {
      throw notAllowed(NOT_MERGEABLE);
    }
    requireAllowed(repo, req.method());
    if (pr.isDraft()) {
      throw notAllowed("Pull Request is still a draft");
    }
    Optional<String> headSha = git.branch(repo.getId(), pr.getHeadRef());
    Optional<String> baseSha = git.branch(repo.getId(), pr.getBaseRef());
    if (headSha.isEmpty() || baseSha.isEmpty()) {
      throw notAllowed(NOT_MERGEABLE);
    }
    if (req.sha() != null && !req.sha().equals(headSha.get())) {
      throw conflict("Head branch was modified. Review and try the merge again.");
    }
    Instant now = Instant.now();
    Account merger = account(caller);
    PersonIdent committer = GitStorage.ident(identities.of(caller, now));
    PersonIdent author =
        req.method() == Method.SQUASH
            ? GitStorage.ident(GitIdentities.of(issue.getUser(), now))
            : committer;
    String sha;
    try {
      sha =
          git.merge(
              repo.getId(),
              req.method(),
              pr.getBaseRef(),
              baseSha.get(),
              headSha.get(),
              message(repo, pr, req, baseSha.get(), headSha.get()),
              author,
              committer);
    } catch (PullRequestGit.MergeFailed e) {
      if (e.conflict()) {
        throw notAllowed(NOT_MERGEABLE);
      }
      throw conflict("Base branch was modified. Review and try the merge again.");
    }
    pr.setShas(headSha.get(), baseSha.get());
    pr.setMerged(merger, now, sha);
    issue.setState(IssueState.CLOSED, null, merger, now);
    pulls.save(pr);
    issues.save(issue);
    repos.pushed(
        repo.getId(),
        caller,
        new RefChange(Constants.R_HEADS + pr.getBaseRef(), baseSha.get(), sha));
    publish(pr, "closed", caller, null, null, Map.of(), mergeRef(pr));
    if (repo.isDeleteBranchOnMerge()
        && !pr.getHeadRef().equals(storage.defaultBranch(repo.getId()))
        && !pulls.anyOpenInto(repo, pr.getHeadRef(), pr)) {
      git.deleteBranch(repo.getId(), pr.getHeadRef(), headSha.get(), committer);
    }
    return new Merged(sha);
  }

  /**
   * What {@code PUT …/merge} asks for.
   *
   * @param title {@code commit_title}, or {@code null} for the repository's default
   * @param message {@code commit_message}, or {@code null} for the repository's default
   */
  public record MergeRequest(String title, String message, String sha, Method method) {}

  /**
   * A merge or squash commit's message, from the request or as the repository's settings say
   * (GitHub's defaults: {@code Merge pull request #1 from owner/branch} with the title, and the
   * title or only commit's subject with the commits' messages).
   */
  private String message(
      Repo repo, PullRequest pr, MergeRequest req, String baseSha, String headSha) {
    Issue issue = pr.getIssue();
    String numbered = issue.getTitle() + " (#" + issue.getNumber() + ")";
    String body = issue.getBody() == null ? "" : issue.getBody();
    String title;
    String message;
    if (req.method() == Method.SQUASH) {
      List<GitStorage.Commit> commits = git.commits(repo.getId(), baseSha, headSha);
      boolean one = commits.size() == 1;
      title =
          one && repo.getSquashMergeCommitTitle().equals("COMMIT_OR_PR_TITLE")
              ? subject(commits.getFirst().message()) + " (#" + issue.getNumber() + ")"
              : numbered;
      message =
          switch (repo.getSquashMergeCommitMessage()) {
            case "PR_BODY" -> body;
            case "BLANK" -> "";
            default ->
                one
                    ? rest(commits.getFirst().message())
                    : String.join(
                        "\n\n", commits.stream().map(c -> "* " + c.message().strip()).toList());
          };
    } else {
      title =
          repo.getMergeCommitTitle().equals("PR_TITLE")
              ? numbered
              : "Merge pull request #"
                  + issue.getNumber()
                  + " from "
                  + repo.getFullName()
                  + "/"
                  + pr.getHeadRef();
      message =
          switch (repo.getMergeCommitMessage()) {
            case "PR_BODY" -> body;
            case "BLANK" -> "";
            default -> issue.getTitle();
          };
    }
    if (req.title() != null) {
      title = req.title();
    }
    if (req.message() != null) {
      message = req.message();
    }
    return message.isEmpty() ? title : title + "\n\n" + message;
  }

  private static String subject(String message) {
    int end = message.indexOf('\n');
    return (end < 0 ? message : message.substring(0, end)).strip();
  }

  private static String rest(String message) {
    int end = message.indexOf('\n');
    return end < 0 ? "" : message.substring(end + 1).strip();
  }

  private static void requireAllowed(Repo repo, Method method) {
    switch (method) {
      case MERGE -> {
        if (!repo.isAllowMergeCommit()) {
          throw notAllowed("Merge commits are not allowed on this repository.");
        }
      }
      case SQUASH -> {
        if (!repo.isAllowSquashMerge()) {
          throw notAllowed("Squash merges are not allowed on this repository.");
        }
      }
      case REBASE -> {
        if (!repo.isAllowRebaseMerge()) {
          throw notAllowed("Rebase merges are not allowed on this repository.");
        }
      }
    }
  }

  /** {@code head}, or {@code owner:head} with the repository's owner: there are no forks. */
  private static String headBranch(Repo repo, PullRequestRequest req) {
    if (req.headRepo() != null && !req.headRepo().equalsIgnoreCase(repo.getName())) {
      throw PullRequestRequest.invalid("head_repo");
    }
    String head = req.head();
    int colon = head.indexOf(':');
    if (colon >= 0) {
      if (!head.substring(0, colon).equalsIgnoreCase(repo.getOwner().getLogin())) {
        throw PullRequestRequest.invalid("head");
      }
      head = head.substring(colon + 1);
    }
    return head;
  }

  private void requireCommits(Repo repo, String base, String baseSha, String head, String headSha) {
    switch (git.relation(repo.getId(), baseSha, headSha)) {
      case UNRELATED ->
          throw PullRequestRequest.custom(
              "The " + head + " branch has no history in common with " + base);
      case NO_COMMITS ->
          throw PullRequestRequest.custom("No commits between " + base + " and " + head);
      case AHEAD -> {}
    }
  }

  private void requireNoOpen(Repo repo, String head, String base, PullRequest except) {
    if (pulls.findOpen(repo, head, base, except).isPresent()) {
      throw PullRequestRequest.custom(
          "A pull request already exists for " + repo.getOwner().getLogin() + ":" + head + ".");
    }
  }

  /**
   * After a pull request was closed or reopened, through this API or the Issues API: tells, with
   * up-to-date refs when it's open again.
   */
  public void stateChanged(PullRequest pr, AuthenticatedAccount caller) {
    boolean open = pr.getIssue().getState() == IssueState.OPEN;
    publish(
        pr,
        open ? "reopened" : "closed",
        caller,
        null,
        null,
        Map.of(),
        open ? refresh(pr) : mergeRef(pr));
  }

  /**
   * Pushes move pull requests: their refs follow their branches, and a push to the head is {@code
   * synchronize} (DESIGN.md §8).
   */
  @EventListener
  @Transactional
  public void on(RefsUpdated event) {
    Optional<Repo> found = repoRows.findById(event.repositoryId());
    if (found.isEmpty()) {
      return;
    }
    Repo repo = found.get();
    for (RefChange change : event.changes()) {
      if (!change.ref().startsWith(Constants.R_HEADS)) {
        continue;
      }
      String branch = change.ref().substring(Constants.R_HEADS.length());
      for (PullRequest pr : pulls.openWith(repo, branch)) {
        Optional<String> head = git.branch(repo.getId(), pr.getHeadRef());
        Optional<String> base = git.branch(repo.getId(), pr.getBaseRef());
        if (head.isEmpty() || base.isEmpty()) {
          continue;
        }
        String before = pr.getHeadSha();
        String merge = refresh(repo, pr, head.get(), base.get());
        if (pr.getHeadRef().equals(branch) && !head.get().equals(before)) {
          publish(pr, "synchronize", event.caller(), before, head.get(), Map.of(), merge);
        }
      }
    }
  }

  /** Brings the pull request's refs and recorded branches up to date; returns the merge commit. */
  private String refresh(Repo repo, PullRequest pr, String headSha, String baseSha) {
    pr.setShas(headSha, baseSha);
    pulls.save(pr);
    return git.updatePullRefs(repo.getId(), pr.getIssue().getNumber(), baseSha, headSha)
        .orElse(null);
  }

  private String refresh(PullRequest pr) {
    Repo repo = pr.getIssue().getRepository();
    Optional<String> head = git.branch(repo.getId(), pr.getHeadRef());
    Optional<String> base = git.branch(repo.getId(), pr.getBaseRef());
    if (head.isEmpty() || base.isEmpty()) {
      return mergeRef(pr);
    }
    return refresh(repo, pr, head.get(), base.get());
  }

  /** The last merge commit: a merged pull request's, or {@code refs/pull/N/merge}. */
  private String mergeRef(PullRequest pr) {
    if (pr.getMergeCommitSha() != null) {
      return pr.getMergeCommitSha();
    }
    return git.ref(
            pr.getIssue().getRepository().getId(),
            "refs/pull/" + pr.getIssue().getNumber() + "/merge")
        .orElse(null);
  }

  private void publish(
      PullRequest pr,
      String action,
      AuthenticatedAccount caller,
      String before,
      String after,
      Map<String, String> changes,
      String mergeSha) {
    events.publishEvent(
        new PullRequestActivity(pr, action, caller, before, after, changes, mergeSha));
  }

  /** A pull request as events show it: as anyone with read access sees it. */
  @Transactional(readOnly = true)
  public View eventView(PullRequest pr) {
    Repo repo = pr.getIssue().getRepository();
    return view(
        new Repos.Visible(repo, RepoPermission.READ),
        storage.defaultBranch(repo.getId()),
        null,
        pr,
        true);
  }

  /**
   * Before a pull request is closed or reopened, through this API or the Issues API: records where
   * the branches point, and refuses to reopen what can't be.
   */
  public void changingState(PullRequest pr, IssueState state) {
    Repo repo = pr.getIssue().getRepository();
    if (state == IssueState.OPEN) {
      reopen(repo, pr);
    } else {
      recordBranches(repo, pr);
    }
    pulls.save(pr);
  }

  private void reopen(Repo repo, PullRequest pr) {
    if (pr.isMerged()) {
      throw PullRequestRequest.custom("Cannot reopen a merged pull request.");
    }
    Optional<String> headSha = git.branch(repo.getId(), pr.getHeadRef());
    Optional<String> baseSha = git.branch(repo.getId(), pr.getBaseRef());
    if (headSha.isEmpty() || baseSha.isEmpty()) {
      throw PullRequestRequest.custom(
          "Cannot reopen: the "
              + (headSha.isEmpty() ? pr.getHeadRef() : pr.getBaseRef())
              + " branch is gone.");
    }
    requireNoOpen(repo, pr.getHeadRef(), pr.getBaseRef(), pr);
    pr.setShas(headSha.get(), baseSha.get());
  }

  /** Records where the branches point now, those that still exist. */
  private void recordBranches(Repo repo, PullRequest pr) {
    pr.setShas(
        git.branch(repo.getId(), pr.getHeadRef()).orElse(pr.getHeadSha()),
        git.branch(repo.getId(), pr.getBaseRef()).orElse(pr.getBaseSha()));
  }

  private View view(Repos.Visible visible, AuthenticatedAccount caller, PullRequest pr) {
    return view(visible, storage.defaultBranch(visible.repo().getId()), caller, pr, true);
  }

  private View view(
      Repos.Visible visible,
      String defaultBranch,
      AuthenticatedAccount caller,
      PullRequest pr,
      boolean full) {
    long id = visible.repo().getId();
    boolean open = pr.getIssue().getState() == IssueState.OPEN;
    Optional<String> liveHead = open ? git.branch(id, pr.getHeadRef()) : Optional.empty();
    Optional<String> liveBase = open ? git.branch(id, pr.getBaseRef()) : Optional.empty();
    String headSha = liveHead.orElse(pr.getHeadSha());
    String baseSha = liveBase.orElse(pr.getBaseSha());
    Mergeability mergeability = null;
    Stats stats = null;
    if (full) {
      stats = git.stats(id, baseSha, headSha);
      if (liveHead.isPresent() && liveBase.isPresent()) {
        mergeability = git.mergeability(id, baseSha, headSha);
      }
    }
    return new View(
        pr, visible, defaultBranch, caller != null, headSha, baseSha, mergeability, stats);
  }

  private PullRequest pullRequest(Repo repo, String number) {
    try {
      return pulls.find(repo, Integer.parseInt(number)).orElseThrow(ApiException::notFound);
    } catch (NumberFormatException e) {
      throw ApiException.notFound();
    }
  }

  private Account account(AuthenticatedAccount caller) {
    return accounts.findById(caller.id()).orElseThrow(ApiException::requiresAuthentication);
  }

  /** The {@code 405} and {@code 409} of {@code pulls/merge} have only a message. */
  private static ApiException notAllowed(String message) {
    return new ApiException(HttpStatus.METHOD_NOT_ALLOWED, message).withoutStatusInBody();
  }

  private static ApiException conflict(String message) {
    return new ApiException(HttpStatus.CONFLICT, message).withoutStatusInBody();
  }

  /** {@code merge_method}: {@code merge}, {@code squash} or {@code rebase}. */
  static Method method(String value) {
    if (value == null) {
      return Method.MERGE;
    }
    return switch (value) {
      case "merge", "squash", "rebase" -> Method.valueOf(value.toUpperCase(Locale.ROOT));
      default -> throw PullRequestRequest.invalid("merge_method");
    };
  }
}
