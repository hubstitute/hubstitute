package eu.vnagy.hubstitute.core.api;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.config.annotation.ContentNegotiationConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * GitHub answers JSON as {@code application/json}, whatever the client accepts: clients send {@code
 * Accept: application/vnd.github+json}, which must not come back as the content type. Endpoints
 * that serve other media types (e.g. raw file contents) handle {@code Accept} themselves.
 */
@Configuration(proxyBeanMethods = false)
public class ApiWebConfiguration implements WebMvcConfigurer {

  @Override
  public void configureContentNegotiation(ContentNegotiationConfigurer configurer) {
    configurer.ignoreAcceptHeader(true).defaultContentType(MediaType.APPLICATION_JSON);
  }
}
