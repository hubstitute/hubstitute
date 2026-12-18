package eu.vnagy.hubstitute.core.auth;

import eu.vnagy.hubstitute.core.git.GitPaths;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;

/**
 * Finds the token in {@code Authorization: Bearer <token>} or {@code Authorization: token <token>},
 * the two schemes GitHub accepts. A header with any other scheme is ignored and the request is
 * anonymous, as on real GitHub (observed).
 *
 * <p>Git clients send HTTP Basic credentials instead (DESIGN.md §7): on git's smart HTTP paths, the
 * token is the password, with any username, or the username, with no password ({@code
 * https://<token>@host/…}), as GitHub accepts both.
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
    if (scheme.equalsIgnoreCase("basic") && GitPaths.matches(request)) {
      return basicToken(schemeAndToken[1]);
    }
    return null;
  }

  private static String basicToken(String encoded) {
    String credentials;
    try {
      credentials = new String(Base64.getDecoder().decode(encoded.strip()), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return null;
    }
    int colon = credentials.indexOf(':');
    String user = colon < 0 ? credentials : credentials.substring(0, colon);
    String password = colon < 0 ? "" : credentials.substring(colon + 1);
    String token = password.isEmpty() ? user : password;
    return token.isEmpty() ? null : token;
  }
}
