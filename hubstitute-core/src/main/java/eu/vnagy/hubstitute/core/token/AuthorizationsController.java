package eu.vnagy.hubstitute.core.token;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.account.AccountRepository;
import eu.vnagy.hubstitute.core.api.ApiException;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import eu.vnagy.hubstitute.core.github.model.ghes.Authorization;
import eu.vnagy.hubstitute.core.github.model.ghes.OauthAuthorizationsCreateAuthorizationRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * GitHub Enterprise Server's (deprecated) OAuth Authorizations API, which hubstitute keeps as the
 * way to create a token for yourself (DESIGN.md §5).
 */
@RestController
public class AuthorizationsController {

  private final AccountRepository accounts;
  private final Tokens tokens;
  private final AuthorizationRepresentations representations;

  public AuthorizationsController(
      AccountRepository accounts, Tokens tokens, AuthorizationRepresentations representations) {
    this.accounts = accounts;
    this.tokens = tokens;
    this.representations = representations;
  }

  /**
   * {@code oauth-authorizations/create-authorization}: a new token for the caller, whichever way
   * they authenticated. hubstitute has no OAuth apps, so {@code client_id} and {@code
   * client_secret} are ignored. Every call creates a new token.
   */
  @PostMapping("/authorizations")
  @ResponseStatus(HttpStatus.CREATED)
  public Authorization create(
      @RequestBody(required = false) OauthAuthorizationsCreateAuthorizationRequest request,
      @AuthenticationPrincipal AuthenticatedAccount caller) {
    if (caller == null) {
      throw ApiException.requiresAuthentication();
    }
    Account account = accounts.findById(caller.id()).orElseThrow(ApiException::notFound);
    Tokens.Description description =
        request == null
            ? new Tokens.Description(null, null, null, null)
            : new Tokens.Description(
                request.scopes(), request.note(), request.noteUrl(), request.fingerprint());
    return representations.created(tokens.create(account, TokenKind.AUTHORIZATION, description));
  }
}
