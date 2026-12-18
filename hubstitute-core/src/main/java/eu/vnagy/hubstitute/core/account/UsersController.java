package eu.vnagy.hubstitute.core.account;

import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.github.model.PrivateUser;
import eu.vnagy.hubstitute.core.github.model.PublicUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class UsersController {

  private final AccountRepository accounts;
  private final UserRepresentations representations;

  public UsersController(AccountRepository accounts, UserRepresentations representations) {
    this.accounts = accounts;
    this.representations = representations;
  }

  /** {@code users/get-authenticated} */
  @GetMapping("/user")
  public PrivateUser getAuthenticated(@AuthenticationPrincipal AuthenticatedAccount caller) {
    if (caller == null) {
      throw ApiException.requiresAuthentication();
    }
    Account account = accounts.findById(caller.id()).orElseThrow(ApiException::notFound);
    return representations.privateUser(account);
  }

  /** {@code users/get-by-username}. Anonymous callers may read users, as on GitHub. */
  @GetMapping("/users/{username}")
  public PublicUser getByUsername(@PathVariable String username) {
    Account account = accounts.findByLogin(username).orElseThrow(ApiException::notFound);
    return representations.publicUser(account);
  }
}
