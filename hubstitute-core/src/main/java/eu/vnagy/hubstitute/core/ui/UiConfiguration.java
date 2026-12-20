package eu.vnagy.hubstitute.core.ui;

import eu.vnagy.hubstitute.core.config.HubstituteProperties;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

/**
 * Serves the web UI at {@link #BASE} (DESIGN.md §9): a path no GitHub URL has, since logins can't
 * start with an underscore. Its assets have content hashes in their names, so they're cached for
 * good; everything else (index.html, config.json) is revalidated, cheaply, with ETags. The UI's own
 * pages (no file extension) are index.html, for its router.
 */
@Configuration
public class UiConfiguration implements WebMvcConfigurer {

  public static final String BASE = "/_hubstitute/ui";

  static final String INDEX = "index.html";

  private final String location;

  public UiConfiguration(HubstituteProperties properties) {
    String configured = properties.ui().location();
    this.location = configured.endsWith("/") ? configured : configured + "/";
  }

  /** Where the built UI is, ending with a slash. */
  String location() {
    return location;
  }

  @Override
  public void addViewControllers(ViewControllerRegistry registry) {
    registry.addRedirectViewController(BASE, BASE + "/");
  }

  @Override
  public void addResourceHandlers(ResourceHandlerRegistry registry) {
    registry
        .addResourceHandler(BASE + "/assets/**")
        .addResourceLocations(location + "assets/")
        .setCacheControl(CacheControl.maxAge(365, TimeUnit.DAYS).cachePublic().immutable())
        .resourceChain(true)
        .addResolver(new PathResourceResolver());
    registry
        .addResourceHandler(BASE + "/**")
        .addResourceLocations(location)
        .setCacheControl(CacheControl.noCache())
        .resourceChain(true)
        .addResolver(new SinglePageAppResolver());
  }

  /** A page of the UI is index.html; a missing file stays a 404. */
  private static final class SinglePageAppResolver extends PathResourceResolver {

    @Override
    protected Resource getResource(String resourcePath, Resource location) throws IOException {
      Resource found = super.getResource(resourcePath, location);
      if (found != null) {
        return found;
      }
      String name = resourcePath.substring(resourcePath.lastIndexOf('/') + 1);
      return name.contains(".") ? null : super.getResource(INDEX, location);
    }
  }
}
