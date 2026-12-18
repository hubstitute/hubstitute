package eu.vnagy.hubstitute.core.api;

import org.springframework.http.HttpStatus;

/** An error answered with GitHub's error body. */
public class ApiException extends RuntimeException {

  private final HttpStatus status;

  public ApiException(HttpStatus status, String message) {
    super(message);
    this.status = status;
  }

  public static ApiException notFound() {
    return new ApiException(HttpStatus.NOT_FOUND, "Not Found");
  }

  public static ApiException requiresAuthentication() {
    return new ApiException(HttpStatus.UNAUTHORIZED, GitHubErrors.REQUIRES_AUTHENTICATION);
  }

  public HttpStatus status() {
    return status;
  }
}
