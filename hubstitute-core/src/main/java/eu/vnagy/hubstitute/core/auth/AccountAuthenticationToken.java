package eu.vnagy.hubstitute.core.auth;

import java.util.List;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/** An authenticated hubstitute account. Site admins get {@code ROLE_ADMIN}. */
public class AccountAuthenticationToken extends AbstractAuthenticationToken {

  public static final String ADMIN_ROLE = "ADMIN";

  private final AuthenticatedAccount account;
  private final Object credentials;

  public AccountAuthenticationToken(AuthenticatedAccount account, Object credentials) {
    super(
        account.siteAdmin()
            ? List.of(new SimpleGrantedAuthority("ROLE_" + ADMIN_ROLE))
            : List.of());
    this.account = account;
    this.credentials = credentials;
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
}
