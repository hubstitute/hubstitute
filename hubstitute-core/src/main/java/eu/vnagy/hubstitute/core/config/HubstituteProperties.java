package eu.vnagy.hubstitute.core.config;

import java.net.URI;
import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * hubstitute's own configuration, under {@code hubstitute.*}.
 *
 * @param externalUrl the base URL clients reach hubstitute at. Every URL in a response is built
 *     from it, because hubstitute usually runs behind a port mapping or an ingress (DESIGN.md §4).
 * @param dataDir where hubstitute keeps what isn't in the database: the bare git repositories,
 *     under {@code repositories/} (DESIGN.md §6). Relative paths are resolved against the working
 *     directory.
 * @param auth identity settings (DESIGN.md §5)
 * @param actions GitHub Actions settings (DESIGN.md §8)
 * @param ui the web UI (DESIGN.md §9)
 */
@ConfigurationProperties("hubstitute")
public record HubstituteProperties(
    @DefaultValue("http://localhost:8080") URI externalUrl,
    @DefaultValue("data") Path dataDir,
    @DefaultValue Auth auth,
    @DefaultValue Actions actions,
    @DefaultValue Ui ui) {

  /**
   * @param clientId the UI's OIDC client: a public one (no secret), with the authorization code
   *     flow and PKCE, and {@code <external-url>/_hubstitute/ui/*} as redirect URI
   * @param issuerUri where the UI's users log in. Optional: by default, {@code auth.issuer-uri},
   *     whose tokens hubstitute accepts
   * @param scope the scopes the UI asks for
   * @param location where the built UI is: in the {@code hubstitute-ui} jar by default
   * @param githubComLinks whether links to github.com in Markdown open the UI's page for the same
   *     repository, if hubstitute has it (links to the external URL always do)
   */
  public record Ui(
      @DefaultValue("hubstitute-ui") String clientId,
      URI issuerUri,
      @DefaultValue("openid profile email") String scope,
      @DefaultValue("classpath:/hubstitute-ui/") String location,
      @DefaultValue("true") boolean githubComLinks) {}

  /**
   * @param secretKey the key Actions secrets are encrypted with in the database: 32 bytes, Base64.
   *     Optional: by default, a key is generated into {@code secret.key} in the data directory the
   *     first time one is needed.
   */
  public record Actions(String secretKey) {}

  /**
   * @param issuerUri the OIDC issuer. Mandatory: it's the only way the first user gets in. Tokens
   *     must carry exactly this {@code iss}.
   * @param jwkSetUri where to fetch the issuer's signing keys. Optional: by default they're found
   *     through the issuer's discovery document. Set it when hubstitute reaches the issuer under a
   *     different URL than clients do, e.g. inside a compose network.
   * @param loginClaim the claim holding the GitHub login
   * @param adminClaim the claim holding roles; a dotted path for nested claims
   * @param adminRole the role that makes a user a site admin
   */
  public record Auth(
      URI issuerUri,
      URI jwkSetUri,
      @DefaultValue("preferred_username") String loginClaim,
      @DefaultValue("realm_access.roles") String adminClaim,
      @DefaultValue("hubstitute-admin") String adminRole) {

    public Auth {
      if (issuerUri == null) {
        throw new IllegalArgumentException(
            "hubstitute.auth.issuer-uri must be set: an OIDC issuer is the only way users get in");
      }
    }
  }
}
