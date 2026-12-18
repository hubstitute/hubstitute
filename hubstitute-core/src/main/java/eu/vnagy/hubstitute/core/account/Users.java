package eu.vnagy.hubstitute.core.account;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.api.ApiException.FieldError;
import io.ebean.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Users a site admin creates ({@code POST /admin/users}), before they ever log in. */
@Service
public class Users {

  private static final String RESOURCE = "User";

  private final AccountRepository accounts;

  public Users(AccountRepository accounts) {
    this.accounts = accounts;
  }

  /**
   * Creates the user. The first OIDC login with that login claims it (DESIGN.md §5). Like GitHub
   * Enterprise Server, hubstitute normalises the login: {@code octo_cat} becomes {@code octo-cat}.
   * Suspending users isn't supported.
   */
  @Transactional
  public Account create(String login, String email, boolean suspended) {
    if (login == null) {
      throw ApiException.validationFailed(FieldError.missing(RESOURCE, "login"));
    }
    if (suspended) {
      throw ApiException.validationFailed(
          FieldError.custom(RESOURCE, "suspended", "hubstitute doesn't suspend users"));
    }
    String normalized = normalize(login);
    if (!Account.isValidLogin(normalized)) {
      throw ApiException.validationFailed(FieldError.invalid(RESOURCE, "login"));
    }
    if (email != null && accounts.existsWithEmail(email)) {
      throw ApiException.validationFailed(FieldError.alreadyExists(RESOURCE, "email"));
    }
    Account user = new Account(AccountType.USER, normalized);
    user.setEmail(email);
    try {
      accounts.save(user);
    } catch (DuplicateKeyException e) {
      throw ApiException.validationFailed(FieldError.alreadyExists(RESOURCE, "login"));
    }
    return user;
  }

  /** Runs of anything but letters and digits become one hyphen; hyphens at the ends go. */
  static String normalize(String login) {
    return login.replaceAll("[^A-Za-z0-9]+", "-").replaceAll("^-+|-+$", "");
  }
}
