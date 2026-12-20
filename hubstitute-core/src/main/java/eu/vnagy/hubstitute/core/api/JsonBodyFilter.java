package eu.vnagy.hubstitute.core.api;

import eu.vnagy.hubstitute.core.git.GitPaths;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Reads every request body as JSON, whatever its {@code Content-Type} says, as GitHub does: {@code
 * curl -d '{…}'} sends {@code application/x-www-form-urlencoded}, and GitHub's own examples rely on
 * that working. The REST API takes no other kind of body, except release asset uploads. Git's smart
 * HTTP is left alone.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
public class JsonBodyFilter extends OncePerRequestFilter {

  private static final String JSON = MediaType.APPLICATION_JSON_VALUE;

  /** {@code repos/upload-release-asset}'s body is the file, of its own content type. */
  private static final java.util.regex.Pattern UPLOAD =
      java.util.regex.Pattern.compile("/repos/[^/]+/[^/]+/releases/[^/]+/assets");

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return GitPaths.matches(request)
        || ("POST".equals(request.getMethod())
            && UPLOAD.matcher(request.getRequestURI()).matches());
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    chain.doFilter(new JsonRequest(request), response);
  }

  private static final class JsonRequest extends HttpServletRequestWrapper {

    JsonRequest(HttpServletRequest request) {
      super(request);
    }

    @Override
    public String getContentType() {
      return JSON;
    }

    @Override
    public String getHeader(String name) {
      return HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(name) ? JSON : super.getHeader(name);
    }
  }
}
