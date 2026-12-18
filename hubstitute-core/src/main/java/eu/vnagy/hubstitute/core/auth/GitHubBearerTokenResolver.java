package eu.vnagy.hubstitute.core.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;

/**
 * Finds the token in {@code Authorization: Bearer <token>} or {@code Authorization: token <token>},
 * the two schemes GitHub accepts. A header with any other scheme is ignored and the request is
 * anonymous, as on real GitHub (observed).
 */
public class GitHubBearerTokenResolver implements BearerTokenResolver {

  @Override
  public String resolve(HttpServletRequest request) {
    String header = request.getHeader(HttpHeaders.AUTHORIZATION);
    if (header == null) {
      return null;
    }
    String[] schemeAndToken = header.strip().split("\\s+", 2);
    if (schemeAndToken.length != 2) {
      return null;
    }
    String scheme = schemeAndToken[0];
    if (scheme.equalsIgnoreCase("bearer") || scheme.equalsIgnoreCase("token")) {
      return schemeAndToken[1];
    }
    return null;
  }
}
