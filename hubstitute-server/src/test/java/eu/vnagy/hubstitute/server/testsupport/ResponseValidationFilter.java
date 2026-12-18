package eu.vnagy.hubstitute.server.testsupport;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * Test-only servlet filter, added to the real application by {@link IntegrationTest}: it sees every
 * response before the client does, and hands it to {@link SpecConformance}.
 */
public class ResponseValidationFilter extends OncePerRequestFilter {

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    ContentCachingResponseWrapper wrapper = new ContentCachingResponseWrapper(response);
    try {
      chain.doFilter(request, wrapper);
    } finally {
      Map<String, List<String>> headers = new LinkedHashMap<>();
      for (String name : wrapper.getHeaderNames()) {
        headers.put(name, List.copyOf(wrapper.getHeaders(name)));
      }
      SpecConformance.check(
          request.getMethod(),
          request.getRequestURI(),
          wrapper.getStatus(),
          wrapper.getContentType(),
          headers,
          wrapper.getContentAsByteArray());
      wrapper.copyBodyToResponse();
    }
  }
}
