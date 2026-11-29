package ar.edu.um.turnos.catalog.shared.security;

import ar.edu.um.turnos.catalog.shared.config.AuthIntrospectionProperties;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.client.support.BasicAuthenticationInterceptor;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

/** Delegates each incoming user-token validation to the authentication authority, backend-turnos. */
@Component
public class TurnosOpaqueTokenIntrospector implements OpaqueTokenIntrospector {

    private final AuthIntrospectionProperties properties;
    private final RestTemplate restTemplate;

    public TurnosOpaqueTokenIntrospector(AuthIntrospectionProperties properties) {
        this.properties = properties;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Math.toIntExact(properties.connectTimeoutMs()));
        requestFactory.setReadTimeout(Math.toIntExact(properties.readTimeoutMs()));
        this.restTemplate = new RestTemplate(requestFactory);
        this.restTemplate.getInterceptors().add(
                new BasicAuthenticationInterceptor(properties.clientId(), properties.clientSecret()));
    }

    @Override
    public OAuth2AuthenticatedPrincipal introspect(String token) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("token", token);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        ResponseEntity<Map<String, Object>> response;
        try {
            response = restTemplate.exchange(
                    properties.uri(), HttpMethod.POST, new HttpEntity<>(form, headers),
                    new ParameterizedTypeReference<>() { });
        } catch (HttpClientErrorException.Unauthorized unauthorized) {
            // A bad/missing service credential must fail closed as an authentication failure,
            // not escape the security filter chain as an unhandled HTTP 500.
            throw new BadOpaqueTokenException("The authentication authority refused introspection.");
        }
        Map<String, Object> responseClaims = response.getBody();
        if (responseClaims == null || !Boolean.TRUE.equals(responseClaims.get("active"))) {
            throw new BadOpaqueTokenException("The authentication authority rejected the token.");
        }
        Map<String, Object> claims = new LinkedHashMap<>(responseClaims);
        normalizeTimeClaim(claims, "exp");
        normalizeTimeClaim(claims, "iat");
        normalizeTimeClaim(claims, "nbf");
        Object subject = claims.get("sub");
        if (!(subject instanceof String name) || name.isBlank()) {
            throw new BadOpaqueTokenException("The authentication authority returned no user identity.");
        }
        Object claim = claims.get("authorities");
        List<GrantedAuthority> authorities = new ArrayList<>();
        if (claim instanceof Collection<?> values) {
            for (Object value : values) {
                if (value instanceof String authority && !authority.isBlank()) {
                    authorities.add(new SimpleGrantedAuthority(authority));
                }
            }
        }
        return new DefaultOAuth2AuthenticatedPrincipal(
                name, claims, authorities);
    }

    private static void normalizeTimeClaim(Map<String, Object> claims, String name) {
        Object claim = claims.get(name);
        if (claim == null || claim instanceof Instant) {
            return;
        }
        if (!(claim instanceof Number epochSeconds)) {
            throw new BadOpaqueTokenException("The authentication authority returned an invalid time claim.");
        }
        claims.put(name, Instant.ofEpochSecond(epochSeconds.longValue()));
    }
}
