package eu.vnagy.hubstitute.core.api;

import eu.vnagy.hubstitute.core.config.HubstituteProperties;
import eu.vnagy.hubstitute.core.ui.UiConfiguration;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

/**
 * Builds the URLs that go into responses, from {@code hubstitute.external-url}.
 *
 * <p>The REST API and the web URLs share one host: {@code url} properties point at {@code
 * {external-url}/users/alice}, {@code html_url} at {@code {external-url}/alice}.
 */
@Component
public class ApiUrls {

  private final String base;

  public ApiUrls(HubstituteProperties properties) {
    this.base = properties.externalUrl().toString().replaceAll("/+$", "");
  }

  /** An API URL. {@code path} starts with a slash and may hold RFC 6570 templates. */
  public String api(String path) {
    return base + brackets(path);
  }

  /** Bots' logins ({@code slug[bot]}) in URLs: as on GitHub, {@code slug%5Bbot%5D}. */
  private static String brackets(String path) {
    return path.replace("[", "%5B").replace("]", "%5D");
  }

  public URI apiUri(String path) {
    return URI.create(api(path));
  }

  /**
   * Encodes a file path, ref name or other text from git for a URL path, keeping its slashes:
   * {@code docs/read me.md} is {@code docs/read%20me.md}.
   */
  public static String encode(String path) {
    return UriUtils.encodePath(path, StandardCharsets.UTF_8);
  }

  /** The same, for a query parameter's value. */
  public static String encodeQuery(String value) {
    return UriUtils.encodeQueryParam(value, StandardCharsets.UTF_8);
  }

  /** A web (HTML) URL, in GitHub's layout: hubstitute redirects it to its web UI's page. */
  public URI htmlUri(String path) {
    return URI.create(base + brackets(path));
  }

  /** A page of hubstitute's web UI. {@code page} starts with a slash and is encoded already. */
  public URI uiUri(String page) {
    return URI.create(base + UiConfiguration.BASE + page);
  }
}
