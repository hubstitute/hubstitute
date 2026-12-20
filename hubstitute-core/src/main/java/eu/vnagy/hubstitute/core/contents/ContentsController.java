package eu.vnagy.hubstitute.core.contents;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.git.RefChange;
import eu.vnagy.hubstitute.core.gitdata.GitDataController;
import eu.vnagy.hubstitute.core.github.model.FileCommit;
import eu.vnagy.hubstitute.core.github.model.ReposCreateOrUpdateFileContentsRequest;
import eu.vnagy.hubstitute.core.github.model.ReposDeleteFileRequest;
import eu.vnagy.hubstitute.core.repo.GitIdentities;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.Repos;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.eclipse.jgit.lib.Constants;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Contents API. Each change is one commit on a branch, by the caller unless the request names a
 * committer, and counts as a push ({@code pushed_at}). Responses are always JSON: the {@code raw}
 * and {@code html} media types aren't supported (DESIGN.md §4).
 */
@RestController
public class ContentsController {

  private final Repos repos;
  private final Contents contents;
  private final ContentRepresentations representations;
  private final GitIdentities identities;
  private final GitStorage git;

  public ContentsController(
      Repos repos,
      Contents contents,
      ContentRepresentations representations,
      GitIdentities identities,
      GitStorage git) {
    this.repos = repos;
    this.contents = contents;
    this.representations = representations;
    this.identities = identities;
    this.git = git;
  }

  /**
   * {@code repos/get-content}: a file, a directory's entries, a symlink or a submodule. Without a
   * path, the root directory.
   */
  @GetMapping("/repos/{owner}/{repo}/contents/{*path}")
  public Object getContent(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String path,
      @RequestParam(required = false) String ref,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.get(owner, repo, caller).repo();
    Contents.Content content = contents.get(r.getId(), trimmed(path), ref);
    return representations.content(r, content, ref != null ? ref : git.defaultBranch(r.getId()));
  }

  /** {@code repos/create-or-update-file-contents}: {@code 201} for a new file, else {@code 200}. */
  @PutMapping("/repos/{owner}/{repo}/contents/{*path}")
  public ResponseEntity<FileCommit> createOrUpdateFileContents(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String path,
      @RequestBody ReposCreateOrUpdateFileContentsRequest request,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.requireWrite(owner, repo, caller).repo();
    if (request.message() == null) {
      throw ApiException.validationFailed(FieldError.missing("Content", "message"));
    }
    if (request.content() == null) {
      throw ApiException.validationFailed(FieldError.missing("Content", "content"));
    }
    Instant now = Instant.now();
    GitStorage.Person committer =
        request.committer() == null
            ? identities.of(caller, now)
            : person(
                "committer",
                request.committer().name(),
                request.committer().email(),
                request.committer().date(),
                now);
    GitStorage.Person author =
        request.author() == null
            ? committer
            : person(
                "author",
                request.author().name(),
                request.author().email(),
                request.author().date(),
                now);
    Contents.Changed changed =
        contents.change(
            r.getId(),
            new Contents.Change(
                trimmed(path),
                GitDataController.base64("Content", request.content()),
                request.sha(),
                request.branch(),
                request.message(),
                author,
                committer));
    repos.pushed(r.getId(), caller, pushed(changed));
    return ResponseEntity.status(changed.created() ? HttpStatus.CREATED : HttpStatus.OK)
        .body(representations.fileCommit(r, changed));
  }

  /**
   * {@code repos/delete-file}: {@code sha} must be the file's current blob. Without a body, {@code
   * message}, {@code sha} and {@code branch} may be query parameters: clients such as {@code
   * hub4j/github-api} send a DELETE's parameters so, and GitHub accepts them.
   */
  @DeleteMapping("/repos/{owner}/{repo}/contents/{*path}")
  public FileCommit deleteFile(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String path,
      @RequestBody(required = false) ReposDeleteFileRequest body,
      @RequestParam(required = false) String message,
      @RequestParam(required = false) String sha,
      @RequestParam(required = false) String branch,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.requireWrite(owner, repo, caller).repo();
    ReposDeleteFileRequest request =
        body != null ? body : new ReposDeleteFileRequest(message, sha, branch, null, null);
    if (request.message() == null) {
      throw ApiException.validationFailed(FieldError.missing("Content", "message"));
    }
    if (request.sha() == null) {
      throw ApiException.validationFailed(FieldError.missing("Content", "sha"));
    }
    Instant now = Instant.now();
    GitStorage.Person committer =
        request.committer() == null
            ? identities.of(caller, now)
            : person(
                "committer", request.committer().name(), request.committer().email(), null, now);
    GitStorage.Person author =
        request.author() == null
            ? committer
            : person("author", request.author().name(), request.author().email(), null, now);
    Contents.Changed changed =
        contents.change(
            r.getId(),
            new Contents.Change(
                trimmed(path),
                null,
                request.sha(),
                request.branch(),
                request.message(),
                author,
                committer));
    repos.pushed(r.getId(), caller, pushed(changed));
    return representations.fileCommit(r, changed);
  }

  /** The branch moved from the commit's parent (none, for a repository's first) to the commit. */
  private static RefChange pushed(Contents.Changed changed) {
    List<String> parents = changed.commit().parents();
    return new RefChange(
        Constants.R_HEADS + changed.branch(),
        parents.isEmpty() ? null : parents.getFirst(),
        changed.commit().sha());
  }

  /**
   * GitHub's documentation: both a name and an email address, or a {@code 422}. The date is ISO
   * 8601.
   */
  private static GitStorage.Person person(
      String field, String name, String email, String date, Instant now) {
    if (name == null) {
      throw ApiException.validationFailed(FieldError.missing("Content", field + ".name"));
    }
    if (email == null) {
      throw ApiException.validationFailed(FieldError.missing("Content", field + ".email"));
    }
    Instant when = now;
    if (date != null) {
      try {
        when = OffsetDateTime.parse(date).toInstant();
      } catch (DateTimeParseException e) {
        throw ApiException.validationFailed(FieldError.invalid("Content", field + ".date"));
      }
    }
    return new GitStorage.Person(name, email, when);
  }

  /** A path's rest, {@code /docs/readme.md/}, is {@code docs/readme.md}. */
  private static String trimmed(String path) {
    return path.replaceAll("^/+|/+$", "");
  }
}
