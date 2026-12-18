package eu.vnagy.hubstitute.core.account;

/**
 * What a validated OIDC token says about its user.
 *
 * @param issuer the token's {@code iss}
 * @param subject the token's {@code sub}
 * @param login the GitHub login, from the configured login claim
 * @param name the {@code name} claim, if any
 * @param email the {@code email} claim, if any
 * @param siteAdmin whether the token carries the configured admin role
 */
public record OidcIdentity(
    String issuer, String subject, String login, String name, String email, boolean siteAdmin) {}
