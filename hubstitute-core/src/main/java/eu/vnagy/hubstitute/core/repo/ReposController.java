package eu.vnagy.hubstitute.core.repo;

import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.github.model.FullRepository;
import eu.vnagy.hubstitute.core.github.model.ReposCreateForAuthenticatedUserRequest;
import eu.vnagy.hubstitute.core.github.model.ReposCreateInOrgRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
public class ReposController {

  private final Repos repos;
  private final RepoRepresentations representations;
  private final GitStorage git;

  public ReposController(Repos repos, RepoRepresentations representations, GitStorage git) {
    this.repos = repos;
    this.representations = representations;
    this.git = git;
  }

  /** {@code repos/create-for-authenticated-user} */
  @PostMapping("/user/repos")
  public ResponseEntity<FullRepository> createForAuthenticatedUser(
      @RequestBody ReposCreateForAuthenticatedUserRequest request,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repos.NewRepo newRepo =
        new Repos.NewRepo(
            request.name(),
            request._private() ? RepoVisibility.PRIVATE : RepoVisibility.PUBLIC,
            request.autoInit(),
            request.gitignoreTemplate(),
            request.licenseTemplate(),
            request.hashAlgorithm() == null ? null : request.hashAlgorithm().getValue(),
            repo -> {
              repo.setDescription(request.description());
              repo.setHomepage(request.homepage());
              repo.setHasIssues(request.hasIssues());
              repo.setHasProjects(request.hasProjects());
              repo.setHasWiki(request.hasWiki());
              repo.setHasDiscussions(request.hasDiscussions());
              repo.setTemplate(request.isTemplate());
              repo.setAllowSquashMerge(request.allowSquashMerge());
              repo.setAllowMergeCommit(request.allowMergeCommit());
              repo.setAllowRebaseMerge(request.allowRebaseMerge());
              repo.setAllowAutoMerge(request.allowAutoMerge());
              repo.setDeleteBranchOnMerge(request.deleteBranchOnMerge());
              if (request.squashMergeCommitTitle() != null) {
                repo.setSquashMergeCommitTitle(request.squashMergeCommitTitle().getValue());
              }
              if (request.squashMergeCommitMessage() != null) {
                repo.setSquashMergeCommitMessage(request.squashMergeCommitMessage().getValue());
              }
              if (request.mergeCommitTitle() != null) {
                repo.setMergeCommitTitle(request.mergeCommitTitle().getValue());
              }
              if (request.mergeCommitMessage() != null) {
                repo.setMergeCommitMessage(request.mergeCommitMessage().getValue());
              }
            });
    return created(repos.createForUser(caller, newRepo));
  }

  /** {@code repos/create-in-org}. {@code team_id} is ignored: hubstitute has no teams yet. */
  @PostMapping("/orgs/{org}/repos")
  public ResponseEntity<FullRepository> createInOrg(
      @PathVariable String org,
      @RequestBody ReposCreateInOrgRequest request,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    boolean isPrivate =
        request.visibility() != null
            ? request.visibility() == ReposCreateInOrgRequest.VisibilityEnum.PRIVATE
            : request._private();
    Repos.NewRepo newRepo =
        new Repos.NewRepo(
            request.name(),
            isPrivate ? RepoVisibility.PRIVATE : RepoVisibility.PUBLIC,
            request.autoInit(),
            request.gitignoreTemplate(),
            request.licenseTemplate(),
            request.hashAlgorithm() == null ? null : request.hashAlgorithm().getValue(),
            repo -> {
              repo.setDescription(request.description());
              repo.setHomepage(request.homepage());
              repo.setHasIssues(request.hasIssues());
              repo.setHasProjects(request.hasProjects());
              repo.setHasWiki(request.hasWiki());
              repo.setTemplate(request.isTemplate());
              repo.setAllowSquashMerge(request.allowSquashMerge());
              repo.setAllowMergeCommit(request.allowMergeCommit());
              repo.setAllowRebaseMerge(request.allowRebaseMerge());
              repo.setAllowAutoMerge(request.allowAutoMerge());
              repo.setDeleteBranchOnMerge(request.deleteBranchOnMerge());
              if (request.useSquashPrTitleAsDefault()) {
                repo.setSquashMergeCommitTitle("PR_TITLE");
              }
              if (request.squashMergeCommitTitle() != null) {
                repo.setSquashMergeCommitTitle(request.squashMergeCommitTitle().getValue());
              }
              if (request.squashMergeCommitMessage() != null) {
                repo.setSquashMergeCommitMessage(request.squashMergeCommitMessage().getValue());
              }
              if (request.mergeCommitTitle() != null) {
                repo.setMergeCommitTitle(request.mergeCommitTitle().getValue());
              }
              if (request.mergeCommitMessage() != null) {
                repo.setMergeCommitMessage(request.mergeCommitMessage().getValue());
              }
            });
    return created(repos.createInOrg(org, caller, newRepo));
  }

  /** {@code repos/get} */
  @GetMapping("/repos/{owner}/{repo}")
  public FullRepository get(
      @PathVariable String owner,
      @PathVariable String repo,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representation(repos.get(owner, repo, caller), caller != null);
  }

  /** {@code repos/update}: only what the body has changes. */
  @PatchMapping("/repos/{owner}/{repo}")
  public FullRepository update(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return representation(repos.update(owner, repo, caller, RepoChanges.parse(body)), true);
  }

  /** {@code repos/delete} */
  @DeleteMapping("/repos/{owner}/{repo}")
  public ResponseEntity<Void> delete(
      @PathVariable String owner,
      @PathVariable String repo,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    repos.delete(owner, repo, caller);
    return ResponseEntity.noContent().build();
  }

  private ResponseEntity<FullRepository> created(Repos.Visible visible) {
    FullRepository body = representation(visible, true);
    return ResponseEntity.status(HttpStatus.CREATED).location(body.url()).body(body);
  }

  private FullRepository representation(Repos.Visible visible, boolean authenticated) {
    return representations.full(visible, git.defaultBranch(visible.repo().getId()), authenticated);
  }
}
