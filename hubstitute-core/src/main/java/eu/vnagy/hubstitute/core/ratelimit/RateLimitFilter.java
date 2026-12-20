package eu.vnagy.hubstitute.core.ratelimit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Gives every REST response GitHub's {@code x-ratelimit-*} headers (DESIGN.md §4). It runs after
 * Spring Security, so it knows whether the caller is authenticated.
 */
@Component
public class RateLimitFilter extends OncePerRequestFilter {

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return request.getRequestURI().startsWith("/_hubstitute/");
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String resource = request.getRequestURI().startsWith("/search/") ? "search" : "core";
    RateLimits.State state = RateLimits.state(resource, RateLimits.authenticated());
    response.setHeader("x-ratelimit-limit", String.valueOf(state.limit()));
    response.setHeader("x-ratelimit-remaining", String.valueOf(state.remaining()));
    response.setHeader("x-ratelimit-reset", String.valueOf(state.reset()));
    response.setHeader("x-ratelimit-used", String.valueOf(state.used()));
    response.setHeader("x-ratelimit-resource", resource);
    chain.doFilter(request, response);
  }
}
