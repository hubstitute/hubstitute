package eu.vnagy.hubstitute.core.repo;

import eu.vnagy.hubstitute.core.account.Account;
import io.ebean.annotation.WhenCreated;
import io.ebean.annotation.WhenModified;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Locale;

/**
 * A repository: its metadata and settings. Its refs and objects live only in git, in a bare
 * repository named after {@link #getId()}, so renames don't move directories.
 *
 * <p>Names are unique per owner case-insensitively, as on GitHub; {@code nameKey} holds the
 * lower-cased name. Settings that only matter for features hubstitute hasn't built yet (merge
 * strategies, discussions, …) are stored and returned, so that clients can set and read them back.
 */
@Entity
@Table(
    name = "repository",
    uniqueConstraints = @UniqueConstraint(columnNames = {"owner_id", "name_key"}))
public class Repo {

  /** GitHub's limit for repository names. */
  public static final int MAX_NAME_LENGTH = 100;

  public static final int MAX_DESCRIPTION_LENGTH = 1024;
  public static final int MAX_HOMEPAGE_LENGTH = 2048;

  /** Numeric, because GitHub's API exposes repository IDs as integers. */
  @Id private Long id;

  @Version private Instant version;

  @ManyToOne(optional = false)
  @JoinColumn(name = "owner_id")
  private Account owner;

  @Column(nullable = false, length = MAX_NAME_LENGTH)
  private String name;

  @Column(nullable = false, length = MAX_NAME_LENGTH)
  private String nameKey;

  @Column(length = MAX_DESCRIPTION_LENGTH)
  private String description;

  @Column(length = MAX_HOMEPAGE_LENGTH)
  private String homepage;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private RepoVisibility visibility;

  @Column(nullable = false)
  private boolean hasIssues = true;

  @Column(nullable = false)
  private boolean hasProjects = true;

  @Column(nullable = false)
  private boolean hasWiki = true;

  @Column(nullable = false)
  private boolean hasDiscussions;

  @Column(nullable = false)
  private boolean hasPullRequests = true;

  @Column(nullable = false, length = 30)
  private String pullRequestCreationPolicy = "all";

  @Column(nullable = false)
  private boolean isTemplate;

  @Column(nullable = false)
  private boolean archived;

  @Column(nullable = false)
  private boolean allowSquashMerge = true;

  @Column(nullable = false)
  private boolean allowMergeCommit = true;

  @Column(nullable = false)
  private boolean allowRebaseMerge = true;

  @Column(nullable = false)
  private boolean allowAutoMerge;

  @Column(nullable = false)
  private boolean allowUpdateBranch;

  @Column(nullable = false)
  private boolean allowForking = true;

  @Column(nullable = false)
  private boolean deleteBranchOnMerge;

  @Column(nullable = false)
  private boolean webCommitSignoffRequired;

  @Column(nullable = false, length = 30)
  private String squashMergeCommitTitle = "COMMIT_OR_PR_TITLE";

  @Column(nullable = false, length = 30)
  private String squashMergeCommitMessage = "COMMIT_MESSAGES";

  @Column(nullable = false, length = 30)
  private String mergeCommitTitle = "MERGE_MESSAGE";

  @Column(nullable = false, length = 30)
  private String mergeCommitMessage = "PR_TITLE";

  /** Whether events start workflow runs, and runs may be dispatched or re-run. */
  @Column(nullable = false)
  private boolean actionsEnabled = true;

  /** Which actions and reusable workflows may run: stored and returned, not enforced. */
  @Column(nullable = false, length = 20)
  private String allowedActions = "all";

  /** Whether actions must be pinned to a full commit SHA: stored and returned, not enforced. */
  @Column(nullable = false)
  private boolean shaPinningRequired;

  /**
   * The number the last issue got. Issues and pull requests share one sequence per repository;
   * {@link RepoRepository#nextIssueNumber} counts it up without touching the repository's metadata.
   */
  @Column(nullable = false)
  private int lastIssueNumber;

  /** When something was last pushed: a historical fact, not a ref. */
  private Instant pushedAt;

  @WhenCreated private Instant createdAt;

  @WhenModified private Instant updatedAt;

  protected Repo() {}

  public Repo(Account owner, String name, RepoVisibility visibility) {
    this.owner = owner;
    this.visibility = visibility;
    setName(name);
  }

  public static String nameKey(String name) {
    return name.toLowerCase(Locale.ROOT);
  }

  public Long getId() {
    return id;
  }

  public Account getOwner() {
    return owner;
  }

  public String getName() {
    return name;
  }

  public void setName(String name) {
    this.name = name;
    this.nameKey = nameKey(name);
  }

  /** {@code owner/name}, GitHub's {@code full_name}. */
  public String getFullName() {
    return owner.getLogin() + "/" + name;
  }

  public String getDescription() {
    return description;
  }

  public void setDescription(String description) {
    this.description = description;
  }

  public String getHomepage() {
    return homepage;
  }

  public void setHomepage(String homepage) {
    this.homepage = homepage;
  }

  public RepoVisibility getVisibility() {
    return visibility;
  }

  public void setVisibility(RepoVisibility visibility) {
    this.visibility = visibility;
  }

  public boolean isPrivate() {
    return visibility == RepoVisibility.PRIVATE;
  }

  public boolean isHasIssues() {
    return hasIssues;
  }

  public void setHasIssues(boolean hasIssues) {
    this.hasIssues = hasIssues;
  }

  public boolean isHasProjects() {
    return hasProjects;
  }

  public void setHasProjects(boolean hasProjects) {
    this.hasProjects = hasProjects;
  }

  public boolean isHasWiki() {
    return hasWiki;
  }

  public void setHasWiki(boolean hasWiki) {
    this.hasWiki = hasWiki;
  }

  public boolean isHasDiscussions() {
    return hasDiscussions;
  }

  public void setHasDiscussions(boolean hasDiscussions) {
    this.hasDiscussions = hasDiscussions;
  }

  public boolean isHasPullRequests() {
    return hasPullRequests;
  }

  public void setHasPullRequests(boolean hasPullRequests) {
    this.hasPullRequests = hasPullRequests;
  }

  public String getPullRequestCreationPolicy() {
    return pullRequestCreationPolicy;
  }

  public void setPullRequestCreationPolicy(String pullRequestCreationPolicy) {
    this.pullRequestCreationPolicy = pullRequestCreationPolicy;
  }

  public boolean isTemplate() {
    return isTemplate;
  }

  public void setTemplate(boolean isTemplate) {
    this.isTemplate = isTemplate;
  }

  public boolean isActionsEnabled() {
    return actionsEnabled;
  }

  public void setActionsEnabled(boolean actionsEnabled) {
    this.actionsEnabled = actionsEnabled;
  }

  public String getAllowedActions() {
    return allowedActions;
  }

  public void setAllowedActions(String allowedActions) {
    this.allowedActions = allowedActions;
  }

  public boolean isShaPinningRequired() {
    return shaPinningRequired;
  }

  public void setShaPinningRequired(boolean shaPinningRequired) {
    this.shaPinningRequired = shaPinningRequired;
  }

  public boolean isArchived() {
    return archived;
  }

  public void setArchived(boolean archived) {
    this.archived = archived;
  }

  public boolean isAllowSquashMerge() {
    return allowSquashMerge;
  }

  public void setAllowSquashMerge(boolean allowSquashMerge) {
    this.allowSquashMerge = allowSquashMerge;
  }

  public boolean isAllowMergeCommit() {
    return allowMergeCommit;
  }

  public void setAllowMergeCommit(boolean allowMergeCommit) {
    this.allowMergeCommit = allowMergeCommit;
  }

  public boolean isAllowRebaseMerge() {
    return allowRebaseMerge;
  }

  public void setAllowRebaseMerge(boolean allowRebaseMerge) {
    this.allowRebaseMerge = allowRebaseMerge;
  }

  public boolean isAllowAutoMerge() {
    return allowAutoMerge;
  }

  public void setAllowAutoMerge(boolean allowAutoMerge) {
    this.allowAutoMerge = allowAutoMerge;
  }

  public boolean isAllowUpdateBranch() {
    return allowUpdateBranch;
  }

  public void setAllowUpdateBranch(boolean allowUpdateBranch) {
    this.allowUpdateBranch = allowUpdateBranch;
  }

  public boolean isAllowForking() {
    return allowForking;
  }

  public void setAllowForking(boolean allowForking) {
    this.allowForking = allowForking;
  }

  public boolean isDeleteBranchOnMerge() {
    return deleteBranchOnMerge;
  }

  public void setDeleteBranchOnMerge(boolean deleteBranchOnMerge) {
    this.deleteBranchOnMerge = deleteBranchOnMerge;
  }

  public boolean isWebCommitSignoffRequired() {
    return webCommitSignoffRequired;
  }

  public void setWebCommitSignoffRequired(boolean webCommitSignoffRequired) {
    this.webCommitSignoffRequired = webCommitSignoffRequired;
  }

  public String getSquashMergeCommitTitle() {
    return squashMergeCommitTitle;
  }

  public void setSquashMergeCommitTitle(String squashMergeCommitTitle) {
    this.squashMergeCommitTitle = squashMergeCommitTitle;
  }

  public String getSquashMergeCommitMessage() {
    return squashMergeCommitMessage;
  }

  public void setSquashMergeCommitMessage(String squashMergeCommitMessage) {
    this.squashMergeCommitMessage = squashMergeCommitMessage;
  }

  public String getMergeCommitTitle() {
    return mergeCommitTitle;
  }

  public void setMergeCommitTitle(String mergeCommitTitle) {
    this.mergeCommitTitle = mergeCommitTitle;
  }

  public String getMergeCommitMessage() {
    return mergeCommitMessage;
  }

  public void setMergeCommitMessage(String mergeCommitMessage) {
    this.mergeCommitMessage = mergeCommitMessage;
  }

  /** The last push, or the creation if nothing was pushed yet: GitHub starts there, too. */
  public Instant getPushedAt() {
    return pushedAt != null ? pushedAt : createdAt;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
