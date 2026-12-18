package eu.vnagy.hubstitute.core.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * {@code X-OAuth-Scopes}: a token's scopes, comma-separated, on every response to a request with a
 * hubstitute token, as GitHub does for OAuth tokens. Scopes aren't enforced (DESIGN.md §5). Runs
 * after Spring Security's filters, which have set the authentication by then.
 */
@Component
public class OAuthScopesFilter extends OncePerRequestFilter {

  public static final String HEADER = "X-OAuth-Scopes";

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (SecurityContextHolder.getContext().getAuthentication()
            instanceof AccountAuthenticationToken token
        && token.scopes() != null) {
      response.setHeader(HEADER, String.join(", ", token.scopes()));
    }
    chain.doFilter(request, response);
  }
}
