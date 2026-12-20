package eu.vnagy.hubstitute.core.auth;

import eu.vnagy.hubstitute.core.account.AccountProvisioning;
import eu.vnagy.hubstitute.core.api.GitHubErrors;
import eu.vnagy.hubstitute.core.app.AppJwtAuthentication;
import eu.vnagy.hubstitute.core.config.HubstituteProperties;
import eu.vnagy.hubstitute.core.token.Tokens;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.SupplierJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Authentication (DESIGN.md §5): stateless, from OIDC JWTs or hubstitute tokens. A credential with
 * one of GitHub's token prefixes ({@code gho_}, …) is a hubstitute token, anything else a JWT.
 *
 * <p>Endpoints decide themselves whether they need a caller, so that each can answer like GitHub
 * does. The only rules here: the {@code /_hubstitute} admin API (except health, job logs, release
 * assets and the web UI with its own API) and GitHub Enterprise Server's {@code /admin} endpoints
 * need a site admin. Those are named one by one: a user called {@code admin} may have repositories,
 * whose git URLs start with {@code /admin/}.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfiguration {

  @Bean
  SecurityFilterChain securityFilterChain(
      HttpSecurity http,
      JwtDecoder jwtDecoder,
      HubstituteProperties properties,
      AccountProvisioning provisioning,
      Tokens tokens,
      AppJwtAuthentication appJwts,
      GitHubErrors errors) {
    GitHubAuthenticationErrors authenticationErrors = new GitHubAuthenticationErrors(errors);
    JwtAuthenticationProvider jwtAuthentication = new JwtAuthenticationProvider(jwtDecoder);
    jwtAuthentication.setJwtAuthenticationConverter(
        new JwtAccountConverter(properties.auth(), provisioning));
    HubstituteTokenAuthentication tokenAuthentication = new HubstituteTokenAuthentication(tokens);
    AuthenticationManager authenticationManager =
        authentication -> {
          BearerTokenAuthenticationToken bearer = (BearerTokenAuthenticationToken) authentication;
          if (Tokens.looksLikeToken(bearer.getToken())) {
            return tokenAuthentication.authenticate(bearer);
          }
          // A GitHub App's JWT, or else one from the identity provider.
          return appJwts
              .authenticate(bearer.getToken())
              .orElseGet(() -> jwtAuthentication.authenticate(bearer));
        };
    return http.csrf(AbstractHttpConfigurer::disable)
        .cors(cors -> cors.configurationSource(signedUrlCors()))
        .httpBasic(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(authorize ->
            authorize
                // Job logs and release assets: the token in the URL is the credential, as in
                // GitHub's signed URLs.
                .requestMatchers(
                    "/_hubstitute/health",
                    "/_hubstitute/health/**",
                    "/_hubstitute/logs/*/*",
                    "/_hubstitute/release-assets/*/*",
                    // The web UI holds no data: it calls the API with the user's token. Its own
                    // API (/_hubstitute/ui/api) checks access as the GitHub API does.
                    "/_hubstitute/ui",
                    "/_hubstitute/ui/**")
                .permitAll()
                .requestMatchers(
                    "/_hubstitute/**",
                    "/admin/users",
                    "/admin/users/*/authorizations",
                    "/admin/organizations")
                .hasRole(AccountAuthenticationToken.ADMIN_ROLE)
                .anyRequest()
                .permitAll())
        .exceptionHandling(e ->
            e.authenticationEntryPoint(authenticationErrors)
                .accessDeniedHandler(authenticationErrors))
        .oauth2ResourceServer(oauth2 ->
            oauth2
                .bearerTokenResolver(new GitHubBearerTokenResolver())
                .authenticationEntryPoint(authenticationErrors)
                .accessDeniedHandler(authenticationErrors)
                .authenticationManagerResolver(_ -> authenticationManager))
        .build();
  }

  /**
   * The signed URLs of job logs and release assets may be read from any web page: their token is
   * their credential, as in GitHub's signed URLs. The web UI needs it when it runs on another
   * origin than the external URL, which the API's redirects point at. The API itself sends no CORS
   * headers.
   */
  private static CorsConfigurationSource signedUrlCors() {
    CorsConfiguration anyOrigin = new CorsConfiguration();
    anyOrigin.addAllowedOrigin(CorsConfiguration.ALL);
    anyOrigin.setAllowedMethods(List.of("GET", "HEAD"));
    // A browser may still send the request's Authorization header, which needs a preflight.
    anyOrigin.addAllowedHeader(CorsConfiguration.ALL);
    anyOrigin.setAllowCredentials(false);
    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/_hubstitute/logs/*/*", anyOrigin);
    source.registerCorsConfiguration("/_hubstitute/release-assets/*/*", anyOrigin);
    return source;
  }

  /**
   * Validates signature, expiry and issuer. The issuer is contacted lazily, on the first token, so
   * hubstitute starts even while the identity provider doesn't run yet.
   */
  @Bean
  JwtDecoder jwtDecoder(HubstituteProperties properties) {
    HubstituteProperties.Auth auth = properties.auth();
    String issuer = auth.issuerUri().toString();
    return new SupplierJwtDecoder(() -> {
      if (auth.jwkSetUri() == null) {
        return JwtDecoders.fromIssuerLocation(issuer);
      }
      NimbusJwtDecoder decoder =
          NimbusJwtDecoder.withJwkSetUri(auth.jwkSetUri().toString()).build();
      decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
      return decoder;
    });
  }
}
