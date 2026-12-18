package eu.vnagy.hubstitute.server.testsupport;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Builds JWTs for tests: by default valid, issued by {@link IdentityProvider} for one user. */
public final class Token {

  public static final String ADMIN_ROLE = "hubstitute-admin";

  private final Map<String, Object> claims = new LinkedHashMap<>();
  private String subject;
  private String issuerId = IdentityProvider.ISSUER_ID;
  private long expirySeconds = 3600;

  private Token(String login) {
    this.subject = "subject-of-" + login;
    claims.put("preferred_username", login);
  }

  /** A token for the user with this login (and the subject {@code subject-of-<login>}). */
  public static Token forUser(String login) {
    return new Token(login);
  }

  public Token subject(String subject) {
    this.subject = subject;
    return this;
  }

  /** Adds the admin role, Keycloak style, next to a default role every token has. */
  public Token admin() {
    return claim("realm_access", Map.of("roles", List.of("default-roles", ADMIN_ROLE)));
  }

  public Token claim(String name, Object value) {
    claims.put(name, value);
    return this;
  }

  public Token withoutClaim(String name) {
    claims.remove(name);
    return this;
  }

  /** Expired an hour ago: well beyond the usual clock skew allowance. */
  public Token expired() {
    this.expirySeconds = -3600;
    return this;
  }

  /**
   * Issued by another issuer of the same provider: a valid signature, but the wrong {@code iss}.
   */
  public Token fromIssuer(String issuerId) {
    this.issuerId = issuerId;
    return this;
  }

  public String serialize() {
    return IdentityProvider.issue(issuerId, subject, claims, expirySeconds).serialize();
  }

  /** The right issuer and claims, but signed by a key the issuer never published. */
  public String serializeSignedByUnknownKey() {
    try {
      RSAKey key = new RSAKeyGenerator(2048).keyID("unknown-key").generate();
      JWTClaimsSet.Builder claimsSet =
          new JWTClaimsSet.Builder()
              .issuer(IdentityProvider.issuerUrl(issuerId))
              .subject(subject)
              .issueTime(new Date())
              .expirationTime(Date.from(Instant.now().plusSeconds(expirySeconds)));
      claims.forEach(claimsSet::claim);
      SignedJWT jwt =
          new SignedJWT(
              new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
              claimsSet.build());
      jwt.sign(new RSASSASigner(key));
      return jwt.serialize();
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
  }
}
