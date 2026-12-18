package eu.vnagy.hubstitute.core.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * GitHub's error body: {@code {"message", "documentation_url", "status"}}, plus {@code errors} for
 * a {@code 422}.
 *
 * <p>Observed on real GitHub: errors that aren't about one operation (authentication, unknown
 * paths) link to the generic REST documentation, and {@code status} is a string. hubstitute links
 * to the generic documentation for every error.
 *
 * <p>A {@code 422}'s body follows the description's {@code validation-error}, which allows no
 * {@code status}: {@code message}, {@code errors} and {@code documentation_url} only.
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

  @JsonInclude(JsonInclude.Include.NON_EMPTY)
  public record Body(
      String message,
      List<ApiException.FieldError> errors,
      @JsonProperty("documentation_url") String documentationUrl,
      String status) {}

  public static Body body(HttpStatus status, String message) {
    return body(status, message, List.of());
  }

  public static Body body(HttpStatus status, String message, List<ApiException.FieldError> errors) {
    return new Body(
        message,
        errors,
        DOCUMENTATION_URL,
        errors.isEmpty() ? String.valueOf(status.value()) : null);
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
