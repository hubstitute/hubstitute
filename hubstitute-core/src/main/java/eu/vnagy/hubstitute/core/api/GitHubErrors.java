package eu.vnagy.hubstitute.core.api;

import eu.vnagy.hubstitute.core.github.model.BasicError;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * GitHub's error body: {@code {"message", "documentation_url", "status"}}.
 *
 * <p>Observed on real GitHub: errors that aren't about one operation (authentication, unknown
 * paths) link to the generic REST documentation, and {@code status} is a string.
 */
@Component
public class GitHubErrors {

  public static final String DOCUMENTATION_URL = "https://docs.github.com/rest";
  public static final String REQUIRES_AUTHENTICATION = "Requires authentication";
  public static final String BAD_CREDENTIALS = "Bad credentials";

  private final JsonMapper jsonMapper;

  public GitHubErrors(JsonMapper jsonMapper) {
    this.jsonMapper = jsonMapper;
  }

  public static BasicError body(HttpStatus status, String message) {
    return new BasicError(message, DOCUMENTATION_URL, null, String.valueOf(status.value()));
  }

  /** Writes an error from outside Spring MVC: from a filter or a security handler. */
  public void write(HttpServletResponse response, HttpStatus status, String message)
      throws IOException {
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.setCharacterEncoding("UTF-8");
    jsonMapper.writeValue(response.getOutputStream(), body(status, message));
  }
}
