package ar.edu.um.turnos.catalog.shared.security;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfigurationSource;

import ar.edu.um.turnos.catalog.shared.config.JwtProperties;

/**
 * Security rules of backend-catalogo.
 *
 * <p>Decisions:</p>
 * <ul>
 *   <li>stateless resource server: user JWTs are validated locally with the HS256 key shared
 *       with {@code backend-turnos}; Turnos is the only issuer;</li>
 *   <li>deny by default: only the health probe is public. Registration and sign-in belong to
 *       {@code backend-turnos}. Synchronization operations require {@code ROLE_DEV}; the other
 *       protected endpoints, including the internal contract consumed by {@code backend-turnos},
 *       require {@code ROLE_USER};</li>
 *   <li>authorization goes one step beyond authentication: the required authority is checked
 *       after the token has been validated, and missing authority returns {@code 403 FORBIDDEN};</li>
 *   <li>the technical JWT of the catedra is never accepted here, never stored and never
 *       exposed to KMP;</li>
 *   <li>signature, lifetime, issuer and user claims are validated locally before authorization;</li>
 *   <li>401/403 are rendered as {@code application/problem+json} with a stable code.</li>
 * </ul>
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@EnableConfigurationProperties(JwtProperties.class)
public class SecurityConfig {

    private static final String TURNOS_ISSUER = "backend-turnos";
    private static final String AUTHORITIES_CLAIM = "authorities";

    /**
     * Public endpoints. Everything else requires a valid end user token with
     * {@code ROLE_USER}.
     */
    private static final String[] PUBLIC_GET_ENDPOINTS = {
            "/api/internal/health",
            "/error"
    };

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   CorsConfigurationSource corsConfigurationSource,
                                                   RestAuthenticationEntryPoint authenticationEntryPoint,
                                                   RestAccessDeniedHandler accessDeniedHandler,
                                                   JwtAuthenticationConverter jwtAuthenticationConverter)
            throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, PUBLIC_GET_ENDPOINTS).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/sync/status").hasAuthority("ROLE_DEV")
                        .requestMatchers(HttpMethod.POST,
                                "/api/internal/sync/force", "/api/internal/sync/run")
                                .hasAuthority("ROLE_DEV")
                        .anyRequest().hasAuthority("ROLE_USER"))
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter))
                        .authenticationEntryPoint(authenticationEntryPoint))
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler));
        return http.build();
    }

    @Bean
    JwtDecoder jwtDecoder(JwtProperties properties) {
        SecretKeySpec key = new SecretKeySpec(
                properties.secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>( JwtValidators.createDefaultWithIssuer(TURNOS_ISSUER), userClaimsValidator()));
        return decoder;
    }

    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authoritiesConverter = new JwtGrantedAuthoritiesConverter();
        authoritiesConverter.setAuthoritiesClaimName(AUTHORITIES_CLAIM);
        authoritiesConverter.setAuthorityPrefix("");

        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authoritiesConverter);
        return converter;
    }

    private static OAuth2TokenValidator<Jwt> userClaimsValidator() {
        return jwt -> {
            if (jwt.getSubject() == null || jwt.getSubject().isBlank()) {
                return invalidToken("JWT subject is missing.");
            }

            Object publicId = jwt.getClaim("publicId");
            try {
                if (!(publicId instanceof String publicIdValue)) {
                    return invalidToken("JWT publicId claim is missing or invalid.");
                }
                UUID.fromString(publicIdValue);
            } catch (IllegalArgumentException invalidPublicId) {
                return invalidToken("JWT publicId claim is missing or invalid.");
            }

            Object authorities = jwt.getClaim(AUTHORITIES_CLAIM);
            if (!(authorities instanceof Collection<?> values)
                    || values.stream().anyMatch(value -> !(value instanceof String name) || name.isBlank())) {
                return invalidToken("JWT authorities claim is missing or invalid.");
            }

            return OAuth2TokenValidatorResult.success();
        };
    }

    private static OAuth2TokenValidatorResult invalidToken(String description) {
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", description, null));
    }

}
