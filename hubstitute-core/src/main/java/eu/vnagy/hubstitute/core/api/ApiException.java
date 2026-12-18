package eu.vnagy.hubstitute.core.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import org.springframework.http.HttpStatus;

/** An error answered with GitHub's error body. */
public class ApiException extends RuntimeException {

  private final HttpStatus status;
  private final List<FieldError> errors;

  public ApiException(HttpStatus status, String message) {
    this(status, message, List.of());
  }

  private ApiException(HttpStatus status, String message, List<FieldError> errors) {
    super(message);
    this.status = status;
    this.errors = List.copyOf(errors);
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
    return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Validation Failed", List.of(errors));
  }

  public HttpStatus status() {
    return status;
  }

  public List<FieldError> errors() {
    return errors;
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
