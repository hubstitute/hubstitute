package eu.vnagy.hubstitute.core.ui;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.config.HubstituteProperties;
import java.io.IOException;
import java.net.URI;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;

/**
 * What the web UI needs to know at startup: where its users log in, and which links in Markdown are
 * to hubstitute's pages.
 */
@RestController
public class UiController {

  /**
   * @param issuer the OIDC issuer the UI logs in to
   * @param clientId the UI's public OIDC client
   * @param scope the scopes it asks for
   * @param externalUrl hubstitute's external URL: links under it open the UI's pages
   * @param githubComLinks whether links to github.com do too, for repositories hubstitute has
   */
  public record UiConfig(
      String issuer, String clientId, String scope, String externalUrl, boolean githubComLinks) {}

  private final UiConfig config;
  private final Resource index;

  public UiController(
      HubstituteProperties properties, UiConfiguration configuration, ResourceLoader loader) {
    HubstituteProperties.Ui ui = properties.ui();
    URI issuer = ui.issuerUri() != null ? ui.issuerUri() : properties.auth().issuerUri();
    this.config =
        new UiConfig(
            issuer.toString(),
            ui.clientId(),
            ui.scope(),
            properties.externalUrl().toString().replaceAll("/+$", ""),
            ui.githubComLinks());
    this.index = loader.getResource(configuration.location() + UiConfiguration.INDEX);
  }

  /**
   * The UI's start page. The resource handler serves every other page, but it answers an empty path
   * with 404 before looking for a file.
   */
  @GetMapping(UiConfiguration.BASE + "/")
  public ResponseEntity<Resource> index(WebRequest request) throws IOException {
    if (!index.exists()) {
      throw ApiException.notFound();
    }
    if (request.checkNotModified(index.lastModified())) {
      return null;
    }
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noCache())
        .contentType(MediaType.TEXT_HTML)
        .body(index);
  }

  @GetMapping(UiConfiguration.BASE + "/config.json")
  public ResponseEntity<UiConfig> config() {
    return ResponseEntity.ok().cacheControl(CacheControl.noCache()).body(config);
  }
}
