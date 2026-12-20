package eu.vnagy.hubstitute.core.auth;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.repo.RepoPermission;
import eu.vnagy.hubstitute.core.token.AccessToken;
import eu.vnagy.hubstitute.core.token.TokenKind;
import eu.vnagy.hubstitute.core.token.Tokens;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;

/**
 * Authenticates requests with a hubstitute token (DESIGN.md §5). The account's admin flag is the
 * one its last JWT set.
 */
public class HubstituteTokenAuthentication {

  private final Tokens tokens;

  public HubstituteTokenAuthentication(Tokens tokens) {
    this.tokens = tokens;
  }

  public Authentication authenticate(BearerTokenAuthenticationToken authentication) {
    String secret = authentication.getToken();
    AccessToken token =
        tokens.find(secret).orElseThrow(() -> new InvalidBearerTokenException("Unknown token"));
    Account account = token.getAccount();
    if (token.getKind() == TokenKind.INSTALLATION) {
      return new AccountAuthenticationToken(
          new AuthenticatedAccount(
              account.getId(),
              account.getLogin(),
              false,
              null,
              new AuthenticatedAccount.Installation(
                  token.getId(),
                  token.getInstallationId(),
                  token.getRepositoryIds(),
                  RepoPermission.valueOf(token.getPermission())),
              null),
          secret,
          token.getScopes());
    }
    return new AccountAuthenticationToken(
        token.getRepositoryId() == null
            ? new AuthenticatedAccount(account.getId(), account.getLogin(), account.isSiteAdmin())
            : new AuthenticatedAccount(
                account.getId(), account.getLogin(), false, token.getRepositoryId()),
        secret,
        token.getScopes());
  }
}
