package eu.vnagy.hubstitute.core.auth;

import java.util.List;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * An authenticated hubstitute account. Site admins get {@code ROLE_ADMIN}. Requests with a
 * hubstitute token carry its scopes; requests with a JWT carry none ({@code null}).
 */
public class AccountAuthenticationToken extends AbstractAuthenticationToken {

  public static final String ADMIN_ROLE = "ADMIN";

  private final AuthenticatedAccount account;
  private final Object credentials;
  private final List<String> scopes;

  public AccountAuthenticationToken(
      AuthenticatedAccount account, Object credentials, List<String> scopes) {
    super(
        account.siteAdmin()
            ? List.of(new SimpleGrantedAuthority("ROLE_" + ADMIN_ROLE))
            : List.of());
    this.account = account;
    this.credentials = credentials;
    this.scopes = scopes;
    setAuthenticated(true);
  }

  @Override
  public AuthenticatedAccount getPrincipal() {
    return account;
  }

  @Override
  public Object getCredentials() {
    return credentials;
  }

  /** The token's scopes, or {@code null} for a JWT. */
  public List<String> scopes() {
    return scopes;
  }
}
