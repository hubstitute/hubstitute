package eu.vnagy.hubstitute.core.gitdata;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.github.model.Blob;
import eu.vnagy.hubstitute.core.github.model.GitCommit;
import eu.vnagy.hubstitute.core.github.model.GitCreateBlobRequest;
import eu.vnagy.hubstitute.core.github.model.GitCreateCommitRequest;
import eu.vnagy.hubstitute.core.github.model.GitTree;
import eu.vnagy.hubstitute.core.github.model.ShortBlob;
import eu.vnagy.hubstitute.core.repo.GitIdentities;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.Repos;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * The Git Data API's blobs, trees and commits. Reading needs read access, creating write access.
 * Objects are only ever added, so creating them works in an empty repository too.
 */
@RestController
public class GitDataController {

  /** GitHub's modes, and the object type each one is for. */
  private static final Map<String, FileMode> MODES =
      Map.of(
          "100644", FileMode.REGULAR_FILE,
          "100755", FileMode.EXECUTABLE_FILE,
          "040000", FileMode.TREE,
          "160000", FileMode.GITLINK,
          "120000", FileMode.SYMLINK);

  private final Repos repos;
  private final GitData git;
  private final GitDataRepresentations representations;
  private final GitIdentities identities;

  public GitDataController(
      Repos repos, GitData git, GitDataRepresentations representations, GitIdentities identities) {
    this.repos = repos;
    this.git = git;
    this.representations = representations;
    this.identities = identities;
  }

  /** {@code git/create-blob}: {@code content} as UTF-8 text or Base64. */
  @PostMapping("/repos/{owner}/{repo}/git/blobs")
  public ResponseEntity<ShortBlob> createBlob(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestBody GitCreateBlobRequest request,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.requireWrite(owner, repo, caller).repo();
    if (request.content() == null) {
      throw ApiException.validationFailed(FieldError.missing("Blob", "content"));
    }
    // The generated request makes a missing or null encoding GitHub's default, utf-8.
    byte[] content =
        switch (request.encoding()) {
          case "utf-8", "utf8" -> request.content().getBytes(StandardCharsets.UTF_8);
          case "base64" -> base64("Blob", request.content());
          default -> throw ApiException.validationFailed(FieldError.invalid("Blob", "encoding"));
        };
    String sha = git.createBlob(r.getId(), content);
    return ResponseEntity.created(representations.blobUrl(r, sha))
        .body(representations.shortBlob(r, sha));
  }

  /** {@code git/get-blob}: the content, always Base64. */
  @GetMapping("/repos/{owner}/{repo}/git/blobs/{fileSha}")
  public Blob getBlob(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String fileSha,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.get(owner, repo, caller).repo();
    return representations.blob(r, git.blob(r.getId(), fileSha).orElseThrow(GitData::notFound));
  }

  /**
   * {@code git/create-tree}. Each entry has a {@code path} and {@code mode}; its {@code type} is
   * optional, but must match the mode. An entry with {@code "sha": null} deletes its path.
   */
  @PostMapping("/repos/{owner}/{repo}/git/trees")
  public ResponseEntity<GitTree> createTree(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestBody JsonNode request,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.requireWrite(owner, repo, caller).repo();
    JsonNode tree = request.path("tree");
    if (!tree.isArray()) {
      throw ApiException.validationFailed(
          tree.isMissingNode()
              ? FieldError.missing("Tree", "tree")
              : FieldError.invalid("Tree", "tree"));
    }
    List<GitData.TreeEdit> edits = new ArrayList<>();
    for (JsonNode entry : tree) {
      edits.add(treeEdit(entry));
    }
    JsonNode baseTree = request.path("base_tree");
    if (!baseTree.isMissingNode() && !baseTree.isNull() && !baseTree.isString()) {
      throw ApiException.validationFailed(FieldError.invalid("Tree", "base_tree"));
    }
    GitData.Tree created =
        git.createTree(r.getId(), baseTree.isString() ? baseTree.asString() : null, edits);
    return ResponseEntity.created(representations.objectUrl(r, Constants.TYPE_TREE, created.sha()))
        .body(representations.tree(r, created));
  }

  private static GitData.TreeEdit treeEdit(JsonNode entry) {
    String path = text(entry, "path");
    String mode = text(entry, "mode");
    if (path == null) {
      throw ApiException.validationFailed(FieldError.missing("Tree", "tree.path"));
    }
    if (mode == null) {
      throw ApiException.validationFailed(FieldError.missing("Tree", "tree.mode"));
    }
    FileMode fileMode = MODES.get(mode);
    if (fileMode == null) {
      throw ApiException.validationFailed(FieldError.invalid("Tree", "tree.mode"));
    }
    String type = text(entry, "type");
    if (type != null && !type.equals(Constants.typeString(fileMode.getObjectType()))) {
      throw ApiException.validationFailed(FieldError.invalid("Tree", "tree.type"));
    }
    if (path.isEmpty() || !GitData.validPath(path)) {
      throw ApiException.validationFailed(FieldError.invalid("Tree", "tree.path"));
    }
    String sha = text(entry, "sha");
    String content = text(entry, "content");
    if (sha != null && content != null) {
      throw ApiException.unprocessable("Must supply either tree.sha or content, not both");
    }
    if (sha == null && content == null && !entry.has("sha")) {
      throw ApiException.validationFailed(FieldError.missing("Tree", "tree.sha"));
    }
    if (content != null && fileMode.getObjectType() != Constants.OBJ_BLOB) {
      throw ApiException.validationFailed(FieldError.invalid("Tree", "tree.content"));
    }
    if (fileMode == FileMode.GITLINK && sha != null && !ObjectId.isId(sha)) {
      throw ApiException.validationFailed(FieldError.invalid("Tree", "tree.sha"));
    }
    return new GitData.TreeEdit(path, fileMode, sha, content);
  }

  private static String text(JsonNode node, String field) {
    JsonNode value = node.path(field);
    if (value.isMissingNode() || value.isNull()) {
      return null;
    }
    if (!value.isString()) {
      throw ApiException.validationFailed(FieldError.invalid("Tree", "tree." + field));
    }
    return value.asString();
  }

  /** {@code git/get-tree}: by tree SHA, or a commit's, branch's or tag's tree. */
  @GetMapping("/repos/{owner}/{repo}/git/trees/{*treeSha}")
  public GitTree getTree(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String treeSha,
      @RequestParam(required = false) String recursive,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.get(owner, repo, caller).repo();
    return representations.tree(
        r,
        git.tree(r.getId(), treeSha.substring(1), recursive != null)
            .orElseThrow(GitData::notFound));
  }

  /**
   * {@code git/create-commit}. The author is the caller unless given, the committer the author
   * unless given; dates default to now. A {@code signature} is stored as the commit's {@code
   * gpgsig}, but not verified.
   */
  @PostMapping("/repos/{owner}/{repo}/git/commits")
  public ResponseEntity<GitCommit> createCommit(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestBody GitCreateCommitRequest request,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.requireWrite(owner, repo, caller).repo();
    if (request.message() == null) {
      throw ApiException.validationFailed(FieldError.missing("Commit", "message"));
    }
    if (request.tree() == null) {
      throw ApiException.validationFailed(FieldError.missing("Commit", "tree"));
    }
    Instant now = Instant.now();
    GitStorage.Person author =
        request.author() == null
            ? identities.of(caller, now)
            : person(
                "author",
                request.author().name(),
                request.author().email(),
                request.author().date(),
                now);
    GitStorage.Person committer =
        request.committer() == null
            ? author
            : person(
                "committer",
                request.committer().name(),
                request.committer().email(),
                request.committer().date(),
                now);
    GitStorage.Commit commit =
        git.createCommit(
            r.getId(),
            new GitData.NewCommit(
                request.message(),
                request.tree(),
                request.parents(),
                author,
                committer,
                request.signature()));
    return ResponseEntity.created(representations.objectUrl(r, Constants.TYPE_COMMIT, commit.sha()))
        .body(representations.commit(r, commit));
  }

  private static GitStorage.Person person(
      String field, String name, String email, OffsetDateTime date, Instant now) {
    if (name == null) {
      throw ApiException.validationFailed(FieldError.missing("Commit", field + ".name"));
    }
    if (email == null) {
      throw ApiException.validationFailed(FieldError.missing("Commit", field + ".email"));
    }
    return new GitStorage.Person(name, email, date == null ? now : date.toInstant());
  }

  /** {@code git/get-commit}. */
  @GetMapping("/repos/{owner}/{repo}/git/commits/{*commitSha}")
  public GitCommit getCommit(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String commitSha,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    Repo r = repos.get(owner, repo, caller).repo();
    return representations.commit(
        r, git.commit(r.getId(), commitSha.substring(1)).orElseThrow(GitData::notFound));
  }

  /** Strict Base64: whitespace (such as GitHub's line breaks) is allowed, nothing else. */
  public static byte[] base64(String resource, String content) {
    try {
      return Base64.getDecoder().decode(content.replaceAll("\\s", ""));
    } catch (IllegalArgumentException e) {
      throw ApiException.validationFailed(FieldError.invalid(resource, "content"));
    }
  }
}
