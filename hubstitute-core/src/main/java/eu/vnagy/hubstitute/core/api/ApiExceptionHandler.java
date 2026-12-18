package eu.vnagy.hubstitute.core.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.databind.DatabindException;

/** Turns errors inside Spring MVC into GitHub's error body. */
@RestControllerAdvice
public class ApiExceptionHandler {

  @ExceptionHandler(ApiException.class)
  ResponseEntity<GitHubErrors.Body> apiException(ApiException e) {
    return ResponseEntity.status(e.status())
        .body(GitHubErrors.body(e.status(), e.getMessage(), e.errors()));
  }

  /**
   * Unknown paths, and known paths with an unsupported method. Real GitHub answers {@code 404 Not
   * Found} for both (observed), not 405.
   */
  @ExceptionHandler({
    NoHandlerFoundException.class,
    NoResourceFoundException.class,
    HttpRequestMethodNotSupportedException.class
  })
  ResponseEntity<GitHubErrors.Body> notFound() {
    return apiException(ApiException.notFound());
  }

  /**
   * A body that isn't JSON gets GitHub's documented {@code 400 Problems parsing JSON}. JSON with a
   * value of the wrong type or outside an enum is a {@code 422} for that field, as GitHub's
   * documentation describes for invalid fields.
   */
  @ExceptionHandler(HttpMessageNotReadableException.class)
  ResponseEntity<GitHubErrors.Body> unreadable(HttpMessageNotReadableException e) {
    if (e.getCause() instanceof DatabindException invalid && !invalid.getPath().isEmpty()) {
      String field = invalid.getPath().getLast().getPropertyName();
      return apiException(
          ApiException.validationFailed(ApiException.FieldError.invalid(null, field)));
    }
    return apiException(new ApiException(HttpStatus.BAD_REQUEST, "Problems parsing JSON"));
  }
}
