package eu.vnagy.hubstitute.core.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Handles {@code X-GitHub-Api-Version} (DESIGN.md §4).
 *
 * <p>hubstitute implements one behaviour: that of the vendored description's version. It accepts
 * every version GitHub currently publishes a description for, because common clients (gh, Octokit)
 * pin the older one, and answers both with that behaviour. A request without the header gets the
 * latest version. Any other version gets {@code 400}, as GitHub's documentation says. The selected
 * version is echoed in {@code X-GitHub-Api-Version-Selected}, like GitHub does.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class ApiVersionFilter extends OncePerRequestFilter {

  public static final String REQUEST_HEADER = "X-GitHub-Api-Version";
  public static final String RESPONSE_HEADER = "X-GitHub-Api-Version-Selected";

  /** The version of the vendored description: see openapi/README.md. */
  public static final String LATEST = "2026-03-10";

  public static final List<String> SUPPORTED = List.of("2022-11-28", LATEST);

  private final GitHubErrors errors;

  public ApiVersionFilter(GitHubErrors errors) {
    this.errors = errors;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return request.getRequestURI().startsWith("/_hubstitute/");
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String requested = request.getHeader(REQUEST_HEADER);
    if (requested == null) {
      requested = LATEST;
    } else if (!SUPPORTED.contains(requested.strip())) {
      errors.write(
          response,
          HttpStatus.BAD_REQUEST,
          "API version '%s' is not supported. Supported versions: %s"
              .formatted(requested, String.join(", ", SUPPORTED)));
      return;
    }
    response.setHeader(RESPONSE_HEADER, requested.strip());
    chain.doFilter(request, response);
  }
}
