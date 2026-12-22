package eu.vnagy.hubstitute.server.ui;

import static org.assertj.core.api.Assertions.assertThat;

import eu.vnagy.hubstitute.server.testsupport.Api;
import eu.vnagy.hubstitute.server.testsupport.IdentityProvider;
import eu.vnagy.hubstitute.server.testsupport.IntegrationTest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * How the web UI is served (DESIGN.md §9): to anyone, since it holds no data; with its hashed
 * assets cached for good, and the rest revalidated.
 */
class UiServingTest extends IntegrationTest {

  private static final String UI = "/_hubstitute/ui/";

  @Test
  void theUiIsASinglePageAppWithAssetsCachedForGood() {
    Api.Response bare = api().get("/_hubstitute/ui");
    assertThat(bare.status()).isEqualTo(302);
    assertThat(bare.header("Location")).endsWith(UI);

    Api.Response index = api().get(UI);
    assertThat(index.status()).isEqualTo(200);
    assertThat(index.header("Content-Type")).startsWith("text/html");
    assertThat(index.header("Cache-Control")).isEqualTo("no-cache");
    assertThat(index.body()).contains("<div id=\"root\"></div>");

    Matcher script =
        Pattern.compile("src=\"(" + UI + "assets/[^\"]+\\.js)\"").matcher(index.body());
    assertThat(script.find()).as(index.body()).isTrue();
    Api.Response asset = api().get(script.group(1));
    assertThat(asset.status()).isEqualTo(200);
    assertThat(asset.header("Content-Type")).startsWith("text/javascript");
    assertThat(asset.header("Cache-Control")).isEqualTo("max-age=31536000, public, immutable");

    // The UI's own pages are index.html; its router shows them.
    Api.Response page = api().get(UI + "repos/octo-org/example-repo/issues/1");
    assertThat(page.status()).isEqualTo(200);
    assertThat(page.body()).isEqualTo(index.body());
    assertThat(page.header("Cache-Control")).isEqualTo("no-cache");

    // A missing file isn't a page.
    assertThat(api().get(UI + "assets/missing.js").status()).isEqualTo(404);
    assertThat(api().get(UI + "missing.txt").status()).isEqualTo(404);
  }

  @Test
  void theUiLearnsWhereToLogInFromItsConfig() {
    Api.Response config = api().get(UI + "config.json");
    assertThat(config.status()).isEqualTo(200);
    assertThat(config.header("Cache-Control")).isEqualTo("no-cache");
    JsonNode json = config.json();
    assertThat(json.get("issuer").asString()).isEqualTo(IdentityProvider.issuerUrl());
    assertThat(json.get("clientId").asString()).isEqualTo("hubstitute-ui");
    assertThat(json.get("scope").asString()).isEqualTo("openid profile email");
    assertThat(json.get("externalUrl").asString()).isEqualTo(baseUrl());
    assertThat(json.get("githubComLinks").asBoolean()).isTrue();
  }
}
