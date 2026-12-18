package eu.vnagy.hubstitute.core.auth;

import eu.vnagy.hubstitute.core.account.AccountProvisioning;
import eu.vnagy.hubstitute.core.api.GitHubErrors;
import eu.vnagy.hubstitute.core.config.HubstituteProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.SupplierJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Authentication (DESIGN.md §5): stateless, from OIDC JWTs only, for now. Phase 2 adds hubstitute
 * tokens.
 *
 * <p>Endpoints decide themselves whether they need a caller, so that each can answer like GitHub
 * does. The only rule here: the {@code /_hubstitute} admin API needs a site admin, except health.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfiguration {

  @Bean
  SecurityFilterChain securityFilterChain(
      HttpSecurity http,
      JwtDecoder jwtDecoder,
      HubstituteProperties properties,
      AccountProvisioning provisioning,
      GitHubErrors errors) {
    GitHubAuthenticationErrors authenticationErrors = new GitHubAuthenticationErrors(errors);
    return http.csrf(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(authorize ->
            authorize
                .requestMatchers("/_hubstitute/health", "/_hubstitute/health/**")
                .permitAll()
                .requestMatchers("/_hubstitute/**")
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
                .jwt(jwt ->
                    jwt.decoder(jwtDecoder)
                        .jwtAuthenticationConverter(
                            new JwtAccountConverter(properties.auth(), provisioning))))
        .build();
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
