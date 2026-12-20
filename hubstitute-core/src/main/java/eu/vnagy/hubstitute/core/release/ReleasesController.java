package eu.vnagy.hubstitute.core.release;

import static eu.vnagy.hubstitute.core.account.UserRepresentations.timestamp;

import eu.vnagy.hubstitute.core.account.UserRepresentations;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiUrls;
import eu.vnagy.hubstitute.core.api.NodeIds;
import eu.vnagy.hubstitute.core.api.Paginator;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.github.model.ReleaseAsset.StateEnum;
import eu.vnagy.hubstitute.core.repo.Repo;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Releases and release assets (DESIGN.md §5, "Releases (v1)"). */
@RestController
public class ReleasesController {

  private static final String REPO = "/repos/{owner}/{repo}/releases";

  private final Releases releases;
  private final UserRepresentations users;
  private final ApiUrls urls;
  private final Paginator paginator;

  public ReleasesController(
      Releases releases, UserRepresentations users, ApiUrls urls, Paginator paginator) {
    this.releases = releases;
    this.users = users;
    this.urls = urls;
    this.paginator = paginator;
  }

  /** {@code repos/list-releases}: newest first. */
  @GetMapping(REPO)
  public ResponseEntity<List<eu.vnagy.hubstitute.core.github.model.Release>> list(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    return paginator.page(
        releases.list(owner, repo, caller).stream().map(this::release).toList(),
        perPage,
        page,
        request);
  }

  /** {@code repos/create-release} */
  @PostMapping(REPO)
  public ResponseEntity<eu.vnagy.hubstitute.core.github.model.Release> create(
      @PathVariable String owner,
      @PathVariable String repo,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(release(releases.create(owner, repo, caller, body)));
  }

  /** {@code repos/get-latest-release} */
  @GetMapping(REPO + "/latest")
  public eu.vnagy.hubstitute.core.github.model.Release latest(
      @PathVariable String owner,
      @PathVariable String repo,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return release(releases.latest(owner, repo, caller));
  }

  /** {@code repos/get-release-by-tag} */
  @GetMapping(REPO + "/tags/{tag}")
  public eu.vnagy.hubstitute.core.github.model.Release byTag(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String tag,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return release(releases.byTag(owner, repo, tag, caller));
  }

  /** {@code repos/get-release} */
  @GetMapping(REPO + "/{id:\\d+}")
  public eu.vnagy.hubstitute.core.github.model.Release get(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String id,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return release(releases.get(owner, repo, id, caller));
  }

  /** {@code repos/update-release} */
  @PatchMapping(REPO + "/{id:\\d+}")
  public eu.vnagy.hubstitute.core.github.model.Release update(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String id,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return release(releases.update(owner, repo, id, caller, body));
  }

  /** {@code repos/delete-release} */
  @DeleteMapping(REPO + "/{id:\\d+}")
  public ResponseEntity<Void> delete(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String id,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    releases.delete(owner, repo, id, caller);
    return ResponseEntity.noContent().build();
  }

  /** {@code repos/list-release-assets} */
  @GetMapping(REPO + "/{id:\\d+}/assets")
  public ResponseEntity<List<eu.vnagy.hubstitute.core.github.model.ReleaseAsset>> assets(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String id,
      @RequestParam(name = "per_page", required = false) String perPage,
      @RequestParam(required = false) String page,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request) {
    return paginator.page(
        releases.assets(owner, repo, id, caller).stream().map(this::asset).toList(),
        perPage,
        page,
        request);
  }

  /**
   * {@code repos/upload-release-asset}: the body is the file. On GitHub, this is another host's;
   * clients take the URL from {@code upload_url}, which names hubstitute.
   */
  @PostMapping(REPO + "/{id}/assets")
  public ResponseEntity<eu.vnagy.hubstitute.core.github.model.ReleaseAsset> upload(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String id,
      @RequestParam(required = false) String name,
      @RequestParam(required = false) String label,
      @RequestHeader(name = "Content-Type", required = false) String contentType,
      @AuthenticationPrincipal AuthenticatedAccount caller,
      HttpServletRequest request)
      throws IOException {
    ReleaseAsset asset;
    try {
      asset =
          releases.upload(
              owner, repo, id, caller, name, label, contentType, request.getInputStream());
    } catch (ApiException e) {
      if (e.status() == HttpStatus.UNPROCESSABLE_CONTENT) {
        // The description's 422 for uploads has no body.
        return ResponseEntity.unprocessableContent().build();
      }
      throw e;
    }
    return ResponseEntity.status(HttpStatus.CREATED).body(asset(asset));
  }

  /**
   * {@code repos/get-release-asset}: its JSON, or, asked for {@code application/octet-stream}, a
   * redirect to the file, as on GitHub.
   */
  @GetMapping(REPO + "/assets/{id}")
  public ResponseEntity<eu.vnagy.hubstitute.core.github.model.ReleaseAsset> asset(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String id,
      @RequestHeader(name = "Accept", required = false) String accept,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    ReleaseAsset asset = releases.asset(owner, repo, id, caller);
    if (accept != null && accept.contains(MediaType.APPLICATION_OCTET_STREAM_VALUE)) {
      return ResponseEntity.status(HttpStatus.FOUND).location(downloadUrl(asset)).build();
    }
    return ResponseEntity.ok(asset(asset));
  }

  /** {@code repos/update-release-asset} */
  @PatchMapping(REPO + "/assets/{id}")
  public eu.vnagy.hubstitute.core.github.model.ReleaseAsset updateAsset(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String id,
      @RequestBody(required = false) JsonNode body,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    return asset(releases.updateAsset(owner, repo, id, caller, body));
  }

  /** {@code repos/delete-release-asset} */
  @DeleteMapping(REPO + "/assets/{id}")
  public ResponseEntity<Void> deleteAsset(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String id,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    releases.deleteAsset(owner, repo, id, caller);
    return ResponseEntity.noContent().build();
  }

  /** {@code browser_download_url}: a redirect to the file, for whoever may read the release. */
  @GetMapping("/{owner}/{repo}/releases/download/{tag}/{name}")
  public ResponseEntity<Void> browserDownload(
      @PathVariable String owner,
      @PathVariable String repo,
      @PathVariable String tag,
      @PathVariable String name,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    ReleaseAsset asset = releases.byBrowserUrl(owner, repo, tag, name, caller);
    return ResponseEntity.status(HttpStatus.FOUND).location(downloadUrl(asset)).build();
  }

  /** The file; the token in the URL is the credential, as in GitHub's signed URLs. */
  @GetMapping("/_hubstitute/release-assets/{id}/{token}")
  public ResponseEntity<Resource> download(@PathVariable String id, @PathVariable String token) {
    long assetId;
    try {
      assetId = Long.parseLong(id);
    } catch (NumberFormatException e) {
      throw ApiException.notFound();
    }
    Releases.Download download = releases.download(assetId, token);
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(download.asset().getContentType()))
        .header(
            "Content-Disposition",
            ContentDisposition.attachment().filename(download.asset().getName()).build().toString())
        .body(new FileSystemResource(download.file()));
  }

  private URI downloadUrl(ReleaseAsset asset) {
    return urls.apiUri(
        "/_hubstitute/release-assets/" + asset.getId() + "/" + asset.getDownloadToken());
  }

  private eu.vnagy.hubstitute.core.github.model.Release release(Releases.Shown shown) {
    Release release = shown.release();
    Repo repo = release.getRepository();
    String api = "/repos/" + repo.getFullName();
    String self = api + "/releases/" + release.getId();
    String tag = ApiUrls.encode(release.getTagName());
    return new eu.vnagy.hubstitute.core.github.model.Release(
        urls.apiUri(self),
        urls.htmlUri("/" + repo.getFullName() + "/releases/tag/" + tag),
        urls.apiUri(self + "/assets"),
        urls.api(self + "/assets{?name,label}"),
        urls.apiUri(api + "/tarball/" + tag),
        urls.apiUri(api + "/zipball/" + tag),
        release.getId().intValue(),
        NodeIds.of("Release", release.getId()),
        release.getTagName(),
        release.getTargetCommitish(),
        release.getName(),
        release.getBody(),
        release.isDraft(),
        release.isPrerelease(),
        false,
        timestamp(release.getCreatedAt()),
        release.getPublishedAt() == null ? null : timestamp(release.getPublishedAt()),
        timestamp(release.getUpdatedAt()),
        users.nonNullSimpleUser(release.getAuthor()),
        shown.assets().stream().map(this::asset).toList(),
        null,
        null,
        null,
        null,
        null);
  }

  private eu.vnagy.hubstitute.core.github.model.ReleaseAsset asset(ReleaseAsset asset) {
    Release release = asset.getRelease();
    Repo repo = release.getRepository();
    return new eu.vnagy.hubstitute.core.github.model.ReleaseAsset(
        urls.apiUri("/repos/" + repo.getFullName() + "/releases/assets/" + asset.getId()),
        urls.htmlUri(
            "/"
                + repo.getFullName()
                + "/releases/download/"
                + ApiUrls.encode(release.getTagName())
                + "/"
                + ApiUrls.encode(asset.getName())),
        asset.getId().intValue(),
        NodeIds.of("ReleaseAsset", asset.getId()),
        asset.getName(),
        asset.getLabel(),
        StateEnum.UPLOADED,
        asset.getContentType(),
        (int) asset.getSize(),
        asset.getDigest(),
        asset.getDownloadCount(),
        timestamp(asset.getCreatedAt()),
        timestamp(asset.getUpdatedAt()),
        users.simpleUser(asset.getUploader()));
  }
}
