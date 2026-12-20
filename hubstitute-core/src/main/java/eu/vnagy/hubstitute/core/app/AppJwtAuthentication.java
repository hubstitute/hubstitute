package eu.vnagy.hubstitute.core.app;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import eu.vnagy.hubstitute.core.auth.AccountAuthenticationToken;
import eu.vnagy.hubstitute.core.auth.AuthenticatedAccount;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.stereotype.Component;

/**
 * Authenticates GitHub Apps by the JWTs they sign (DESIGN.md §5, "GitHub Apps"): RS256, issued by
 * the app's ID or client ID, with {@code iat} and {@code exp} at most ten minutes apart, as GitHub
 * documents. A JWT whose issuer is no app isn't one of these: it goes to the identity provider.
 */
@Component
public class AppJwtAuthentication {

  /** GitHub's limit: ten minutes, and a minute's allowance for clocks. */
  private static final Duration LONGEST = Duration.ofMinutes(10);

  private static final Duration SKEW = Duration.ofMinutes(1);

  private final AppRepository apps;

  AppJwtAuthentication(AppRepository apps) {
    this.apps = apps;
  }

  /** The app's authentication, if the JWT is an app's; {@code 401} if it is but isn't valid. */
  public Optional<Authentication> authenticate(String credentials) {
    SignedJWT jwt;
    JWTClaimsSet claims;
    try {
      jwt = SignedJWT.parse(credentials);
      claims = jwt.getJWTClaimsSet();
    } catch (ParseException e) {
      return Optional.empty();
    }
    Object issuer = claims.getClaim("iss");
    if (issuer == null) {
      return Optional.empty();
    }
    String iss =
        issuer instanceof Number number ? String.valueOf(number.longValue()) : issuer.toString();
    Optional<App> found =
        iss.matches("\\d{1,18}") ? apps.find(Long.parseLong(iss)) : apps.byClientId(iss);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    App app = found.get();
    if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm())
        || !verified(jwt, app)
        || !current(claims.getIssueTime(), claims.getExpirationTime())) {
      throw new InvalidBearerTokenException("Invalid app JWT");
    }
    return Optional.of(
        new AccountAuthenticationToken(
            new AuthenticatedAccount(
                app.getBot().getId(), app.getBot().getLogin(), false, null, null, app.getId()),
            credentials,
            List.of()));
  }

  private static boolean verified(SignedJWT jwt, App app) {
    try {
      return jwt.verify(new RSASSAVerifier(AppKeys.publicKey(app.getPublicKey())));
    } catch (JOSEException e) {
      return false;
    }
  }

  /** Issued, not expired, and expiring no more than ten minutes from now. */
  private static boolean current(Date issuedAt, Date expiresAt) {
    if (issuedAt == null || expiresAt == null) {
      return false;
    }
    Instant now = Instant.now();
    return !issuedAt.toInstant().isAfter(now.plus(SKEW))
        && expiresAt.toInstant().isAfter(now)
        && !expiresAt.toInstant().isAfter(now.plus(LONGEST).plus(SKEW));
  }
}
