package eu.vnagy.hubstitute.core.account;

/** The login a token asks for already belongs to another account. */
public class LoginTakenException extends RuntimeException {

  public LoginTakenException(String login) {
    super("The login '%s' already belongs to another account".formatted(login));
  }
}
