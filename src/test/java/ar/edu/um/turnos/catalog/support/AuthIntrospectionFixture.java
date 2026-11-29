package ar.edu.um.turnos.catalog.support;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/** Test double for the Turnos introspection authority; production always makes the HTTP call. */
public final class AuthIntrospectionFixture {

    private static final JwtDecoder DECODER = decoder();

    private AuthIntrospectionFixture() {
    }

    public static OAuth2AuthenticatedPrincipal authenticate(String token) {
        try {
            Jwt jwt = DECODER.decode(token);
            List<String> authorities = jwt.getClaimAsStringList("authorities");
            List<GrantedAuthority> granted = authorities.stream()
                    .map(role -> (GrantedAuthority) new SimpleGrantedAuthority(role)).toList();
            return new DefaultOAuth2AuthenticatedPrincipal(
                    jwt.getSubject(), Map.of("authorities", authorities), granted);
        } catch (RuntimeException invalid) {
            throw new OAuth2AuthenticationException(new OAuth2Error("invalid_token"));
        }
    }

    private static JwtDecoder decoder() {
        SecretKeySpec key = new SecretKeySpec(
                TestEnvironment.TEST_JWT_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer("backend-turnos"));
        return decoder;
    }
}
