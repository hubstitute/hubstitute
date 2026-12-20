package eu.vnagy.hubstitute.core.ratelimit;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code rate-limit/get}. GitHub also answers a deprecated top-level {@code rate}, a copy of {@code
 * core}; the vendored description doesn't have it, so neither does hubstitute.
 */
@RestController
public class RateLimitController {

  /** Its headers are the {@link RateLimitFilter}'s, core's: asking doesn't count. */
  @GetMapping("/rate_limit")
  public Map<String, Object> rateLimit() {
    return Map.of("resources", RateLimits.all(RateLimits.authenticated()));
  }
}
