package eu.vnagy.hubstitute.core.release;

import eu.vnagy.hubstitute.core.account.AccountRepository;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.git.GitStorage;
import eu.vnagy.hubstitute.core.git.RefChange;
import eu.vnagy.hubstitute.core.repo.Repo;
import eu.vnagy.hubstitute.core.repo.RepoPermission;
import eu.vnagy.hubstitute.core.repo.Repos;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;

/**
 * Releases and their assets (DESIGN.md §5, "Releases (v1)").
 *
 * <p>Reading takes read access to the repository, changing push access. Drafts are only visible
 * with push access. Publishing a release whose tag doesn't exist makes the tag, at {@code
 * target_commitish}. Asset files live in the repository's directory, under {@code release-assets/},
 * so they go with it.
 */
@Service
public class Releases {

  private static final String RELEASE = "Release";
  private static final String ASSET = "ReleaseAsset";

  private final SecureRandom random = new SecureRandom();
  private final Repos repos;
  private final ReleaseRepository releases;
  private final AccountRepository accounts;
  private final GitStorage storage;

  public Releases(
      Repos repos, ReleaseRepository releases, AccountRepository accounts, GitStorage storage) {
    this.repos = repos;
    this.releases = releases;
    this.accounts = accounts;
    this.storage = storage;
  }

  /** A release, with its assets, and whether the caller is authenticated. */
  public record Shown(Release release, List<ReleaseAsset> assets) {}

  @Transactional(readOnly = true)
  public List<Shown> list(String owner, String name, AuthenticatedAccount caller) {
    Repos.Visible visible = repos.get(owner, name, caller);
    return releases.releases(visible.repo(), drafts(visible)).stream().map(this::shown).toList();
  }

  @Transactional(readOnly = true)
  public Shown get(String owner, String name, String id, AuthenticatedAccount caller) {
    Repos.Visible visible = repos.get(owner, name, caller);
    return shown(release(visible, id));
  }

  @Transactional(readOnly = true)
  public Shown latest(String owner, String name, AuthenticatedAccount caller) {
    Repos.Visible visible = repos.get(owner, name, caller);
    return shown(releases.latest(visible.repo()).orElseThrow(ApiException::notFound));
  }

  @Transactional(readOnly = true)
  public Shown byTag(String owner, String name, String tag, AuthenticatedAccount caller) {
    Repos.Visible visible = repos.get(owner, name, caller);
    return shown(
        releases.byTag(visible.repo(), tag, drafts(visible)).orElseThrow(ApiException::notFound));
  }

  /** {@code repos/create-release}: makes the tag unless it exists, or the release is a draft. */
  @Transactional
  public Shown create(String owner, String name, AuthenticatedAccount caller, JsonNode body) {
    Repo repo = repos.requireWrite(owner, name, caller).repo();
    requireObject(body);
    String tag = string(body, "tag_name");
    if (tag == null) {
      throw ApiException.validationFailed(FieldError.missing(RELEASE, "tag_name"));
    }
    Release release =
        new Release(repo, accounts.findById(caller.id()).orElseThrow(ApiException::notFound));
    release.setTargetCommitish(
        Optional.ofNullable(string(body, "target_commitish"))
            .orElseGet(() -> storage.defaultBranch(repo.getId())));
    release.setName(string(body, "name"));
    release.setBody(string(body, "body"));
    release.setPrerelease(bool(body, "prerelease", false));
    release.setDraft(bool(body, "draft", false), Instant.now());
    tag(release, tag, caller);
    releases.save(release);
    return shown(release);
  }

  /** {@code repos/update-release}: publishing a draft makes its tag, if need be. */
  @Transactional
  public Shown update(
      String owner, String name, String id, AuthenticatedAccount caller, JsonNode body) {
    Repos.Visible visible = repos.requireWrite(owner, name, caller);
    Release release = release(visible, id);
    requireObject(body);
    String target = string(body, "target_commitish");
    if (target != null) {
      release.setTargetCommitish(target);
    }
    if (body.has("name")) {
      release.setName(string(body, "name"));
    }
    if (body.has("body")) {
      release.setBody(string(body, "body"));
    }
    release.setPrerelease(bool(body, "prerelease", release.isPrerelease()));
    release.setDraft(bool(body, "draft", release.isDraft()), Instant.now());
    String tag = string(body, "tag_name");
    tag(release, tag == null ? release.getTagName() : tag, caller);
    releases.save(release);
    return shown(release);
  }

  /** {@code repos/delete-release}: with its assets; the tag stays, as on GitHub. */
  @Transactional
  public void delete(String owner, String name, String id, AuthenticatedAccount caller) {
    Release release = release(repos.requireWrite(owner, name, caller), id);
    List<ReleaseAsset> assets = releases.assets(release);
    releases.delete(release);
    long repoId = release.getRepository().getId();
    afterCommit(() -> assets.forEach(asset -> deleteFile(repoId, asset.getId())));
  }

  @Transactional(readOnly = true)
  public List<ReleaseAsset> assets(
      String owner, String name, String releaseId, AuthenticatedAccount caller) {
    return releases.assets(release(repos.get(owner, name, caller), releaseId));
  }

  @Transactional(readOnly = true)
  public ReleaseAsset asset(String owner, String name, String id, AuthenticatedAccount caller) {
    Repos.Visible visible = repos.get(owner, name, caller);
    return asset(visible, id);
  }

  /**
   * {@code repos/upload-release-asset}: the file, as the body. {@code 422} without a name, or with
   * the name of another of the release's assets.
   */
  @Transactional
  public ReleaseAsset upload(
      String owner,
      String name,
      String releaseId,
      AuthenticatedAccount caller,
      String fileName,
      String label,
      String contentType,
      InputStream content) {
    Repos.Visible visible = repos.requireWrite(owner, name, caller);
    Release release = release(visible, releaseId);
    if (fileName == null || fileName.isBlank()) {
      throw ApiException.validationFailed(FieldError.missing(ASSET, "name"));
    }
    if (releases.asset(release, fileName).isPresent()) {
      throw ApiException.validationFailed(FieldError.alreadyExists(ASSET, "name"));
    }
    long repoId = visible.repo().getId();
    Path directory = directory(repoId);
    Path upload;
    long size;
    String digest;
    try {
      Files.createDirectories(directory);
      upload = Files.createTempFile(directory, "upload-", ".tmp");
      MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
      try (OutputStream out = new DigestOutputStream(Files.newOutputStream(upload), sha256)) {
        size = content.transferTo(out);
      }
      digest = "sha256:" + HexFormat.of().formatHex(sha256.digest());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
    byte[] token = new byte[20];
    random.nextBytes(token);
    ReleaseAsset asset =
        new ReleaseAsset(
            release,
            fileName,
            label == null || label.isBlank() ? null : label,
            contentType == null ? "application/octet-stream" : contentType,
            size,
            digest,
            accounts.findById(caller.id()).orElseThrow(ApiException::notFound),
            HexFormat.of().formatHex(token));
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCompletion(int status) {
            if (status != STATUS_COMMITTED) {
              deleteQuietly(upload);
              if (asset.getId() != null) {
                deleteFile(repoId, asset.getId());
              }
            }
          }
        });
    releases.save(asset);
    GitStorage.io(() -> Files.move(upload, directory.resolve(String.valueOf(asset.getId()))));
    return asset;
  }

  /** {@code repos/update-release-asset}: its name and label. */
  @Transactional
  public ReleaseAsset updateAsset(
      String owner, String name, String id, AuthenticatedAccount caller, JsonNode body) {
    ReleaseAsset asset = asset(repos.requireWrite(owner, name, caller), id);
    requireObject(body);
    String newName = string(body, "name");
    if (newName != null && !newName.equals(asset.getName())) {
      if (releases.asset(asset.getRelease(), newName).isPresent()) {
        throw ApiException.validationFailed(FieldError.alreadyExists(ASSET, "name"));
      }
      asset.setName(newName);
    }
    if (body.has("label")) {
      asset.setLabel(string(body, "label"));
    }
    releases.save(asset);
    return asset;
  }

  @Transactional
  public void deleteAsset(String owner, String name, String id, AuthenticatedAccount caller) {
    ReleaseAsset asset = asset(repos.requireWrite(owner, name, caller), id);
    releases.delete(asset);
    long repoId = asset.getRelease().getRepository().getId();
    afterCommit(() -> deleteFile(repoId, asset.getId()));
  }

  /**
   * {@code /{owner}/{repo}/releases/download/{tag}/{name}}: the asset, for whoever may read the
   * release.
   */
  @Transactional(readOnly = true)
  public ReleaseAsset byBrowserUrl(
      String owner, String name, String tag, String fileName, AuthenticatedAccount caller) {
    Repos.Visible visible = repos.get(owner, name, caller);
    return releases
        .byTag(visible.repo(), tag, drafts(visible))
        .flatMap(release -> releases.asset(release, fileName))
        .orElseThrow(ApiException::notFound);
  }

  /** A download, by the URL's token: the asset and its file; counted. */
  public record Download(ReleaseAsset asset, Path file) {}

  @Transactional
  public Download download(long id, String token) {
    ReleaseAsset asset = releases.download(id, token).orElseThrow(ApiException::notFound);
    releases.downloaded(asset);
    return new Download(
        asset,
        directory(asset.getRelease().getRepository().getId())
            .resolve(String.valueOf(asset.getId())));
  }

  private Shown shown(Release release) {
    return new Shown(release, releases.assets(release));
  }

  /** Whether the caller sees drafts: with push access. */
  private static boolean drafts(Repos.Visible visible) {
    return visible.permission().atLeast(RepoPermission.WRITE);
  }

  private Release release(Repos.Visible visible, String id) {
    return parse(id)
        .flatMap(n -> releases.release(visible.repo(), n, drafts(visible)))
        .orElseThrow(ApiException::notFound);
  }

  private ReleaseAsset asset(Repos.Visible visible, String id) {
    return parse(id)
        .flatMap(n -> releases.asset(visible.repo(), n))
        .filter(asset -> !asset.getRelease().isDraft() || drafts(visible))
        .orElseThrow(ApiException::notFound);
  }

  /**
   * Gives the release its tag: a valid tag name, taken by no other release. A published release
   * whose tag doesn't exist makes it, at {@code target_commitish} (a branch or a commit SHA).
   */
  private void tag(Release release, String tag, AuthenticatedAccount caller) {
    Repo repo = release.getRepository();
    if (!Repository.isValidRefName(Constants.R_TAGS + tag)) {
      throw ApiException.validationFailed(FieldError.invalid(RELEASE, "tag_name"));
    }
    if (releases.tagTaken(repo, tag, release.getId())) {
      throw ApiException.validationFailed(FieldError.alreadyExists(RELEASE, "tag_name"));
    }
    release.setTagName(tag);
    if (release.isDraft()) {
      return;
    }
    String created =
        storage.with(
            repo.getId(),
            repository -> {
              if (repository.exactRef(Constants.R_TAGS + tag) != null) {
                return null;
              }
              ObjectId target = target(repository, release.getTargetCommitish());
              RefUpdate update = repository.updateRef(Constants.R_TAGS + tag);
              update.setNewObjectId(target);
              update.setExpectedOldObjectId(ObjectId.zeroId());
              RefUpdate.Result result = update.update();
              if (result != RefUpdate.Result.NEW) {
                throw ApiException.conflict("Could not create the tag " + tag + ": " + result);
              }
              return target.name();
            });
    if (created != null) {
      repos.pushed(repo.getId(), caller, new RefChange(Constants.R_TAGS + tag, null, created));
    }
  }

  /** A branch, or a commit's full SHA; {@code 422} otherwise. */
  private static ObjectId target(Repository repository, String commitish) throws IOException {
    var branch = repository.exactRef(Constants.R_HEADS + commitish);
    if (branch != null) {
      return branch.getObjectId();
    }
    if (ObjectId.isId(commitish)) {
      try (RevWalk walk = new RevWalk(repository)) {
        return walk.parseCommit(ObjectId.fromString(commitish)).getId();
      } catch (org.eclipse.jgit.errors.MissingObjectException
          | org.eclipse.jgit.errors.IncorrectObjectTypeException e) {
        // Not a commit of this repository.
      }
    }
    throw ApiException.validationFailed(FieldError.invalid(RELEASE, "target_commitish"));
  }

  private Path directory(long repoId) {
    return storage.directory(repoId).resolve("release-assets");
  }

  private void deleteFile(long repoId, long assetId) {
    deleteQuietly(directory(repoId).resolve(String.valueOf(assetId)));
  }

  private static void deleteQuietly(Path file) {
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      // Deleting the repository removes it later.
    }
  }

  private static void afterCommit(Runnable action) {
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            action.run();
          }
        });
  }

  private static Optional<Long> parse(String id) {
    try {
      return Optional.of(Long.parseLong(id));
    } catch (NumberFormatException e) {
      return Optional.empty();
    }
  }

  private static void requireObject(JsonNode body) {
    if (body == null || !body.isObject()) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "Problems parsing JSON");
    }
  }

  private static String string(JsonNode body, String field) {
    JsonNode node = body.path(field);
    if (node.isMissingNode() || node.isNull()) {
      return null;
    }
    if (!node.isString()) {
      throw ApiException.validationFailed(FieldError.invalid(RELEASE, field));
    }
    return node.stringValue();
  }

  private static boolean bool(JsonNode body, String field, boolean otherwise) {
    JsonNode node = body.path(field);
    if (node.isMissingNode() || node.isNull()) {
      return otherwise;
    }
    if (!node.isBoolean()) {
      throw ApiException.validationFailed(FieldError.invalid(RELEASE, field));
    }
    return node.booleanValue();
  }
}
