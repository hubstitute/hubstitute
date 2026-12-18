package eu.vnagy.hubstitute.core.auth;

import org.springframework.security.core.AuthenticationException;

/**
 * A validly signed token that can't become a hubstitute user, e.g. because its login claim is
 * missing. Real GitHub has no such case; hubstitute answers {@code 401} with a message that says
 * what's wrong, because it's almost always a configuration mistake.
 */
public class InvalidIdentityException extends AuthenticationException {

  public InvalidIdentityException(String message) {
    super(message);
  }
}
