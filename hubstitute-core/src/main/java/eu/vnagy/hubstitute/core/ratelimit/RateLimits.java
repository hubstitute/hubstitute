package eu.vnagy.hubstitute.core.ratelimit;

import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * GitHub's documented primary rate limits, fixed (DESIGN.md §4, "Rate limits"): they never run out,
 * and nothing is counted. Windows are whole hours, so {@code reset} is the next one.
 */
final class RateLimits {

  /** A resource's limit: for authenticated callers, and for anonymous ones. */
  private record Limit(int authenticated, int anonymous) {}

  private static final Map<String, Limit> RESOURCES = new LinkedHashMap<>();

  static {
    RESOURCES.put("core", new Limit(5000, 60));
    RESOURCES.put("search", new Limit(30, 10));
    RESOURCES.put("graphql", new Limit(5000, 0));
    RESOURCES.put("integration_manifest", new Limit(5000, 5000));
    RESOURCES.put("code_search", new Limit(10, 0));
  }

  private RateLimits() {}

  /** One resource's state, as {@code rate-limit}. */
  record State(int limit, int remaining, long reset, int used) {}

  static State state(String resource, boolean authenticated) {
    Limit limit = RESOURCES.get(resource);
    int value = authenticated ? limit.authenticated() : limit.anonymous();
    return new State(value, value, reset(), 0);
  }

  static Map<String, State> all(boolean authenticated) {
    Map<String, State> all = new LinkedHashMap<>();
    RESOURCES.keySet().forEach(resource -> all.put(resource, state(resource, authenticated)));
    return all;
  }

  /** Whether the request is authenticated. */
  static boolean authenticated() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    return authentication != null && authentication.getPrincipal() instanceof AuthenticatedAccount;
  }

  private static long reset() {
    long now = Instant.now().getEpochSecond();
    return (now / 3600 + 1) * 3600;
  }
}
