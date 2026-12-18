package eu.vnagy.hubstitute.core.auth;

import eu.vnagy.hubstitute.core.api.GitHubErrors;
import eu.vnagy.hubstitute.core.git.GitPaths;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

/** Authentication and authorisation failures, with GitHub's error body and messages. */
public class GitHubAuthenticationErrors implements AuthenticationEntryPoint, AccessDeniedHandler {

  private final GitHubErrors errors;

  public GitHubAuthenticationErrors(GitHubErrors errors) {
    this.errors = errors;
  }

  /**
   * No credentials where they're needed: "Requires authentication". A token that isn't valid: "Bad
   * credentials", as on GitHub, which doesn't say why.
   */
  @Override
  public void commence(
      HttpServletRequest request, HttpServletResponse response, AuthenticationException e)
      throws IOException {
    String message =
        switch (e) {
          case InsufficientAuthenticationException _ -> GitHubErrors.REQUIRES_AUTHENTICATION;
          case InvalidIdentityException invalid -> invalid.getMessage();
          default -> GitHubErrors.BAD_CREDENTIALS;
        };
    if (GitPaths.matches(request)) {
      // Lets git ask for other credentials.
      response.setHeader(HttpHeaders.WWW_AUTHENTICATE, GitPaths.BASIC_CHALLENGE);
    }
    errors.write(response, HttpStatus.UNAUTHORIZED, message);
  }

  @Override
  public void handle(
      HttpServletRequest request, HttpServletResponse response, AccessDeniedException e)
      throws IOException {
    errors.write(response, HttpStatus.FORBIDDEN, "Must be a site administrator");
  }
}
