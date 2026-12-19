package eu.vnagy.hubstitute.core.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import org.springframework.http.HttpStatus;

/** An error answered with GitHub's error body. */
public class ApiException extends RuntimeException {

  private final HttpStatus status;
  private final List<FieldError> errors;
  private final boolean statusInBody;

  public ApiException(HttpStatus status, String message) {
    this(status, message, List.of(), true);
  }

  private ApiException(
      HttpStatus status, String message, List<FieldError> errors, boolean statusInBody) {
    super(message);
    this.status = status;
    this.errors = List.copyOf(errors);
    this.statusInBody = statusInBody;
  }

  public static ApiException notFound() {
    return new ApiException(HttpStatus.NOT_FOUND, "Not Found");
  }

  public static ApiException requiresAuthentication() {
    return new ApiException(HttpStatus.UNAUTHORIZED, GitHubErrors.REQUIRES_AUTHENTICATION);
  }

  public static ApiException forbidden(String message) {
    return new ApiException(HttpStatus.FORBIDDEN, message);
  }

  /** GitHub's {@code 422 Validation Failed}, with one entry per invalid field. */
  public static ApiException validationFailed(FieldError... errors) {
    return new ApiException(
        HttpStatus.UNPROCESSABLE_CONTENT, "Validation Failed", List.of(errors), false);
  }

  /**
   * A {@code 422} with a message of its own and no {@code errors}, as GitHub answers some invalid
   * requests (e.g. {@code Reference already exists}). Like every {@code 422}, without {@code
   * status}.
   */
  public static ApiException unprocessable(String message) {
    return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, message, List.of(), false);
  }

  public static ApiException conflict(String message) {
    return new ApiException(HttpStatus.CONFLICT, message);
  }

  /**
   * The same error, with only {@code message} and {@code documentation_url} in its body: for
   * responses whose schema in the description allows nothing else.
   */
  public ApiException withoutStatusInBody() {
    return new ApiException(status, getMessage(), errors, false);
  }

  public HttpStatus status() {
    return status;
  }

  public List<FieldError> errors() {
    return errors;
  }

  /** Whether the body has {@code status}: not for {@code 422}s (see {@link GitHubErrors}). */
  public boolean statusInBody() {
    return statusInBody;
  }

  /**
   * One entry of a {@code 422}'s {@code errors}. GitHub's codes: {@code missing_field}, {@code
   * invalid}, {@code already_exists}, {@code custom} (with a message).
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record FieldError(String resource, String field, String code, String message) {

    public static FieldError missing(String resource, String field) {
      return new FieldError(resource, field, "missing_field", null);
    }

    public static FieldError invalid(String resource, String field) {
      return new FieldError(resource, field, "invalid", null);
    }

    public static FieldError alreadyExists(String resource, String field) {
      return new FieldError(resource, field, "already_exists", null);
    }

    public static FieldError custom(String resource, String field, String message) {
      return new FieldError(resource, field, "custom", message);
    }
  }
}
