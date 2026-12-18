package eu.vnagy.hubstitute.core.api;

import eu.vnagy.hubstitute.core.config.HubstituteProperties;
import java.net.URI;
import org.springframework.stereotype.Component;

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
    return base + path;
  }

  public URI apiUri(String path) {
    return URI.create(api(path));
  }

  /** A web (HTML) URL. */
  public URI htmlUri(String path) {
    return URI.create(base + path);
  }
}
