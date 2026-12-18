package eu.vnagy.hubstitute.core.api;

import eu.vnagy.hubstitute.core.github.model.BasicError;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** Turns errors inside Spring MVC into GitHub's error body. */
@RestControllerAdvice
public class ApiExceptionHandler {

  @ExceptionHandler(ApiException.class)
  ResponseEntity<BasicError> apiException(ApiException e) {
    return ResponseEntity.status(e.status()).body(GitHubErrors.body(e.status(), e.getMessage()));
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
  ResponseEntity<BasicError> notFound() {
    return apiException(ApiException.notFound());
  }
}
