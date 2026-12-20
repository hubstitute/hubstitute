package eu.vnagy.hubstitute.server.repos;

import static eu.vnagy.hubstitute.server.testsupport.Api.bearer;
import static eu.vnagy.hubstitute.server.testsupport.Api.json;
import static eu.vnagy.hubstitute.server.testsupport.GitHubErrorAssertions.assertValidationFailed;
import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.Bootstrap;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import eu.vnagy.hubstitute.server.testsupport.SignedUrls;
import eu.vnagy.hubstitute.server.testsupport.Token;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.kohsuke.github.GHAsset;
import org.kohsuke.github.GHRelease;
import org.kohsuke.github.GHRepository;
import tools.jackson.databind.JsonNode;

/** Releases and their assets (DESIGN.md §5, "Releases (v1)"). */
class ReleasesTest extends IntegrationTest {

  private static final byte[] TOOL = "#!/bin/sh\necho the tool\n".getBytes(StandardCharsets.UTF_8);

  private static final HttpClient FOLLOWING =
      HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();

  private Bootstrap bootstrap;
  private Token owner;
  private String login;
  private String repo;
  private String pat;
  private GHRepository repository;

  @BeforeEach
  void repository() throws Exception {
    bootstrap = new Bootstrap(api());
    owner = bootstrap.loggedInUser("owner");
    login = bootstrap.login(owner);
    Api.Response created =
        api().post("/user/repos", json("name", "tools", "auto_init", true), bearer(owner));
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    repo = "/repos/" + login + "/tools";
    pat = bootstrap.tokenFor(login, "repo");
    repository = github(pat).getRepository(login + "/tools");
  }

  @Test
  void aClientCreatesAReleaseUploadsAnAssetAndDownloadsIt() throws Exception {
    GHRelease release =
        repository.createRelease("v1.0.0").name("Version 1").body("The first one").create();

    assertThat(release.getTagName()).isEqualTo("v1.0.0");
    assertThat(release.getName()).isEqualTo("Version 1");
    assertThat(release.getTargetCommitish()).isEqualTo("main");
    assertThat(release.isDraft()).isFalse();
    assertThat(release.getPublished_at()).isNotNull();
    assertThat(release.getUploadUrl())
        .startsWith(baseUrl() + repo + "/releases/" + release.getId() + "/assets{");
    // The tag didn't exist: the release made it, at the default branch.
    assertThat(api().get(repo + "/git/ref/tags/v1.0.0", owner).status()).isEqualTo(200);

    GHAsset asset =
        release.uploadAsset("tool.sh", new ByteArrayInputStream(TOOL), "application/x-sh");

    assertThat(asset.getName()).isEqualTo("tool.sh");
    assertThat(asset.getSize()).isEqualTo(TOOL.length);
    assertThat(asset.getContentType()).isEqualTo("application/x-sh");
    assertThat(asset.getState()).isEqualTo("uploaded");
    JsonNode json = api().get(repo + "/releases/assets/" + asset.getId(), owner).json();
    assertThat(json.get("digest").asString())
        .isEqualTo(
            "sha256:"
                + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(TOOL)));
    assertThat(json.get("uploader").get("login").asString()).isEqualTo(login);
    assertThat(json.get("browser_download_url").asString())
        .isEqualTo(baseUrl() + "/" + login + "/tools/releases/download/v1.0.0/tool.sh");

    // As curl -L and Octokit do: the API URL with Accept: application/octet-stream, following the
    // redirect. Then the browser URL.
    HttpResponse<byte[]> viaApi =
        FOLLOWING.send(
            HttpRequest.newBuilder(
                    URI.create(baseUrl() + repo + "/releases/assets/" + asset.getId()))
                .header("Accept", "application/octet-stream")
                .header("Authorization", "token " + pat)
                .build(),
            HttpResponse.BodyHandlers.ofByteArray());
    assertThat(viaApi.statusCode()).isEqualTo(200);
    assertThat(viaApi.body()).isEqualTo(TOOL);
    assertThat(viaApi.headers().firstValue("Content-Type")).hasValue("application/x-sh");
    HttpResponse<byte[]> viaBrowser =
        FOLLOWING.send(
            HttpRequest.newBuilder(
                    URI.create(baseUrl() + "/" + login + "/tools/releases/download/v1.0.0/tool.sh"))
                .build(),
            HttpResponse.BodyHandlers.ofByteArray());
    assertThat(viaBrowser.statusCode()).isEqualTo(200);
    assertThat(viaBrowser.body()).isEqualTo(TOOL);
    assertThat(
            api()
                .get(repo + "/releases/assets/" + asset.getId(), owner)
                .json()
                .get("download_count")
                .asInt())
        .isEqualTo(2);

    GHRelease again = repository.getReleaseByTagName("v1.0.0");
    assertThat(again.getId()).isEqualTo(release.getId());
    assertThat(again.listAssets().toList()).extracting(GHAsset::getName).containsExactly("tool.sh");
    assertThat(repository.getLatestRelease().getId()).isEqualTo(release.getId());
    assertThat(repository.getRelease(release.getId()).getBody()).isEqualTo("The first one");
  }

  @Test
  void releasesAreListedNewestFirstAndTheLatestIsNoPrerelease() throws Exception {
    GHRelease first = repository.createRelease("v1").create();
    GHRelease second = repository.createRelease("v2").create();
    GHRelease pre = repository.createRelease("v3-rc1").prerelease(true).create();

    assertThat(repository.listReleases().toList())
        .extracting(GHRelease::getId)
        .containsExactly(pre.getId(), second.getId(), first.getId());
    assertThat(repository.getLatestRelease().getId()).isEqualTo(second.getId());
    Api.Response page = api().get(repo + "/releases?per_page=1", owner);
    assertThat(page.json()).hasSize(1);
    assertThat(page.header("Link")).contains("rel=\"next\"");
  }

  @Test
  void aReleaseIsUpdatedAndDeletedWithItsAssets() throws Exception {
    GHRelease release = repository.createRelease("v1").create();
    GHAsset asset = release.uploadAsset("a.txt", new ByteArrayInputStream(TOOL), "text/plain");

    GHRelease updated =
        release.update().name("Renamed").body("New notes").prerelease(true).tag("v1.1").update();

    assertThat(updated.getName()).isEqualTo("Renamed");
    assertThat(updated.getTagName()).isEqualTo("v1.1");
    assertThat(updated.isPrerelease()).isTrue();
    assertThat(api().get(repo + "/git/ref/tags/v1.1", owner).status()).isEqualTo(200);
    Api.Response renamed =
        api()
            .patch(
                repo + "/releases/assets/" + asset.getId(),
                json("name", "b.txt", "label", "The B file"),
                bearer(owner));
    assertThat(renamed.status()).as(renamed.body()).isEqualTo(200);
    assertThat(renamed.json().get("name").asString()).isEqualTo("b.txt");
    assertThat(renamed.json().get("label").asString()).isEqualTo("The B file");

    release.delete();

    assertThat(api().get(repo + "/releases/" + release.getId(), owner).status()).isEqualTo(404);
    assertThat(api().get(repo + "/releases/assets/" + asset.getId(), owner).status())
        .isEqualTo(404);
    // The tag stays, as on GitHub.
    assertThat(api().get(repo + "/git/ref/tags/v1.1", owner).status()).isEqualTo(200);
  }

  @Test
  void anAssetIsDeleted() throws Exception {
    GHRelease release = repository.createRelease("v1").create();
    GHAsset asset = release.uploadAsset("a.txt", new ByteArrayInputStream(TOOL), "text/plain");

    asset.delete();

    assertThat(release.listAssets().toList()).isEmpty();
    assertThat(api().delete(repo + "/releases/assets/" + asset.getId(), bearer(owner)).status())
        .isEqualTo(404);
  }

  @Test
  void draftsAreForThoseWithPushAccessAndMakeNoTag() throws Exception {
    Token reader = bootstrap.loggedInUser("reader");
    GHRelease draft = repository.createRelease("v2").draft(true).create();

    assertThat(draft.isDraft()).isTrue();
    // hub4j can't read a draft's published_at (null): the JSON then.
    assertThat(
            api()
                .get(repo + "/releases/" + draft.getId(), owner)
                .json()
                .get("published_at")
                .isNull())
        .isTrue();
    assertThat(api().get(repo + "/git/ref/tags/v2", owner).status()).isEqualTo(404);
    assertThat(api().get(repo + "/releases/" + draft.getId(), reader).status()).isEqualTo(404);
    assertThat(api().get(repo + "/releases", reader).json()).isEmpty();
    assertThat(api().get(repo + "/releases/latest", owner).status()).isEqualTo(404);
    assertThat(api().get(repo + "/releases/tags/v2", owner).status()).isEqualTo(200);
    assertThat(api().get(repo + "/releases/tags/v2", reader).status()).isEqualTo(404);

    // Publishing makes the tag.
    GHRelease published = draft.update().draft(false).update();
    assertThat(published.getPublished_at()).isNotNull();
    assertThat(api().get(repo + "/git/ref/tags/v2", owner).status()).isEqualTo(200);
    assertThat(api().get(repo + "/releases/" + draft.getId(), reader).status()).isEqualTo(200);
  }

  @Test
  void anExistingTagIsUsedAndACommitishCanBeABranchOrASha() throws Exception {
    String sha =
        api().get(repo + "/git/ref/heads/main", owner).json().get("object").get("sha").asString();
    assertThat(
            api()
                .post(
                    repo + "/git/refs",
                    json("ref", "refs/tags/existing", "sha", sha),
                    bearer(owner))
                .status())
        .isEqualTo(201);

    assertThat(release(json("tag_name", "existing", "target_commitish", "nope")).status())
        .isEqualTo(201);
    assertThat(release(json("tag_name", "at-sha", "target_commitish", sha)).status())
        .isEqualTo(201);
    assertThat(
            api()
                .get(repo + "/git/ref/tags/at-sha", owner)
                .json()
                .get("object")
                .get("sha")
                .asString())
        .isEqualTo(sha);
    assertValidationFailed(
        release(json("tag_name", "missing-target", "target_commitish", "no-such-branch")),
        "Release",
        "target_commitish",
        "invalid");
    assertValidationFailed(
        release(json("tag_name", "existing")), "Release", "tag_name", "already_exists");
    assertValidationFailed(release(json("name", "no tag")), "Release", "tag_name", "missing_field");
    assertValidationFailed(release(json("tag_name", "bad..tag")), "Release", "tag_name", "invalid");
    assertThat(release("not json").status()).isEqualTo(400);
  }

  @Test
  void uploadsAreCheckedAndNeedPushAccess() throws Exception {
    Token reader = bootstrap.loggedInUser("reader");
    long id = repository.createRelease("v1").create().getId();
    String assets = repo + "/releases/" + id + "/assets";
    repository.getRelease(id).uploadAsset("a.txt", new ByteArrayInputStream(TOOL), "text/plain");

    assertThat(upload(assets + "?name=a.txt", owner).status()).isEqualTo(422);
    assertThat(upload(assets, owner).status()).isEqualTo(422);
    assertThat(upload(assets + "?name=b.txt", reader).status()).isEqualTo(403);
    assertThat(upload(repo + "/releases/999999/assets?name=c.txt", owner).status()).isEqualTo(404);
    assertThat(release(json("tag_name", "v9"), reader).status()).isEqualTo(403);
    // Readers download.
    assertThat(api().get(repo + "/releases/" + id + "/assets", reader).json()).hasSize(1);
    Api.Response label = upload(assets + "?name=c.txt&label=The%20C", owner);
    assertThat(label.status()).as(label.body()).isEqualTo(201);
    assertThat(label.json().get("label").asString()).isEqualTo("The C");
    assertThat(api().get("/" + login + "/tools/releases/download/v1/nope.txt").status())
        .isEqualTo(404);
  }

  @Test
  void privateRepositoriesHideTheirReleases() throws Exception {
    Token stranger = bootstrap.loggedInUser("stranger");
    assertThat(api().patch(repo, json("private", true), bearer(owner)).status()).isEqualTo(200);
    GHRelease release = repository.createRelease("v1").create();
    GHAsset asset = release.uploadAsset("a.txt", new ByteArrayInputStream(TOOL), "text/plain");

    assertThat(api().get(repo + "/releases", stranger).status()).isEqualTo(404);
    assertThat(api().get("/" + login + "/tools/releases/download/v1/a.txt").status())
        .isEqualTo(404);
    Api.Response redirect =
        api()
            .get(
                repo + "/releases/assets/" + asset.getId(),
                "Accept",
                "application/octet-stream",
                "Authorization",
                "token " + pat);
    assertThat(redirect.status()).isEqualTo(302);
    // The redirect's URL needs no credentials: its token is one.
    String location = redirect.header("Location");
    Api.Response file = api().get(location.substring(location.indexOf("/_hubstitute/")));
    assertThat(file.status()).isEqualTo(200);
    assertThat(file.body()).isEqualTo(new String(TOOL, StandardCharsets.UTF_8));
    assertThat(api().get("/_hubstitute/release-assets/" + asset.getId() + "/wrong").status())
        .isEqualTo(404);
    SignedUrls.assertReadableFromAnyOrigin(
        api(), location.substring(location.indexOf("/_hubstitute/")));
  }

  private Api.Response release(String body) {
    return release(body, owner);
  }

  private Api.Response release(String body, Token token) {
    return api().post(repo + "/releases", body, bearer(token));
  }

  private Api.Response upload(String path, Token token) throws Exception {
    HttpResponse<String> response =
        HttpClient.newHttpClient()
            .send(
                HttpRequest.newBuilder(URI.create(baseUrl() + path))
                    .header("Authorization", "Bearer " + token.serialize())
                    .header("Content-Type", "text/plain")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(TOOL))
                    .build(),
                HttpResponse.BodyHandlers.ofString());
    return new Api.Response(response);
  }
}
