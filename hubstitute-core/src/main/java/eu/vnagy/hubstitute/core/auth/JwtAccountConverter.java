package eu.vnagy.hubstitute.core.auth;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.account.AccountProvisioning;
import eu.vnagy.hubstitute.core.account.LoginTakenException;
import eu.vnagy.hubstitute.core.account.OidcIdentity;
import eu.vnagy.hubstitute.core.config.HubstituteProperties;
import java.util.Collection;
import java.util.Map;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Turns a validated JWT into an authenticated account, creating or updating the user on the way
 * (DESIGN.md §5).
 */
public class JwtAccountConverter implements Converter<Jwt, AbstractAuthenticationToken> {

  private final HubstituteProperties.Auth config;
  private final AccountProvisioning provisioning;

  public JwtAccountConverter(HubstituteProperties.Auth config, AccountProvisioning provisioning) {
    this.config = config;
    this.provisioning = provisioning;
  }

  @Override
  public AbstractAuthenticationToken convert(Jwt jwt) {
    OidcIdentity identity =
        new OidcIdentity(
            jwt.getClaimAsString("iss"),
            jwt.getSubject(),
            login(jwt),
            jwt.getClaimAsString("name"),
            jwt.getClaimAsString("email"),
            isAdmin(jwt));
    try {
      Account account = provisioning.provision(identity);
      return new AccountAuthenticationToken(
          new AuthenticatedAccount(account.getId(), account.getLogin(), account.isSiteAdmin()),
          jwt,
          null);
    } catch (LoginTakenException e) {
      throw new InvalidIdentityException(e.getMessage());
    }
  }

  private String login(Jwt jwt) {
    String login = jwt.getClaimAsString(config.loginClaim());
    if (!Account.isValidLogin(login)) {
      throw new InvalidIdentityException(
          "The token's '%s' claim is not a valid GitHub login: %s"
              .formatted(config.loginClaim(), login));
    }
    return login;
  }

  /** Follows the dotted claim path; the value may be a list of roles or a single role. */
  private boolean isAdmin(Jwt jwt) {
    Object value = jwt.getClaims();
    for (String segment : config.adminClaim().split("\\.")) {
      if (!(value instanceof Map<?, ?> map)) {
        return false;
      }
      value = map.get(segment);
    }
    return switch (value) {
      case Collection<?> roles -> roles.contains(config.adminRole());
      case String role -> role.equals(config.adminRole());
      case null, default -> false;
    };
  }
}
