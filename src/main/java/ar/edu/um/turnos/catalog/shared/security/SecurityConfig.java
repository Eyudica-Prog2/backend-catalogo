package ar.edu.um.turnos.catalog.shared.security;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfigurationSource;

import ar.edu.um.turnos.catalog.shared.config.AuthIntrospectionProperties;

/**
 * Security rules of backend-catalogo.
 *
 * <p>Decisions:</p>
 * <ul>
 *   <li>stateless resource server: user tokens are introspected by {@code backend-turnos}
 *       on every protected request; Catalogo does not possess the signing key;</li>
 *   <li>deny by default: only the health probe and servlet error dispatch are public.
 *       Registration and sign-in belong to {@code backend-turnos}.
 *       Everything else, including the public search and the internal contract consumed by
 *       {@code backend-turnos}, requires a valid token;</li>
 *   <li>authorization goes one step beyond authentication: every protected endpoint requires
 *       the authority {@code ROLE_USER}, so a token that authenticates a user without that
 *       role is answered {@code 403 FORBIDDEN} instead of being silently accepted;</li>
 *   <li>the technical JWT of the catedra is never accepted here, never stored and never
 *       exposed to KMP;</li>
 *   <li>the signature, lifetime, issuer and user claims are validated by the authentication
 *       authority before this service accepts the request;</li>
 *   <li>401/403 are rendered as {@code application/problem+json} with a stable code.</li>
 * </ul>
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@EnableConfigurationProperties(AuthIntrospectionProperties.class)
public class SecurityConfig {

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
                                                   OpaqueTokenIntrospector introspector)
            throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, PUBLIC_GET_ENDPOINTS).permitAll()
                        .anyRequest().hasAuthority("ROLE_USER"))
                .oauth2ResourceServer(oauth2 -> oauth2
                        .opaqueToken(token -> token.introspector(introspector))
                        .authenticationEntryPoint(authenticationEntryPoint))
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler));
        return http.build();
    }

}
