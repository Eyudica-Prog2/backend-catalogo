package ar.edu.um.turnos.catalog.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ar.edu.um.turnos.catalog.shared.config.AuthIntrospectionProperties;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;

class TurnosOpaqueTokenIntrospectorTest {

    @Test
    void postsTokenWithInternalBasicCredentialsAndMapsUserAuthorities() throws Exception {
        try (MockWebServer turnos = new MockWebServer()) {
            turnos.enqueue(new MockResponse().setHeader("Content-Type", "application/json")
                    .setBody("{\"active\":true,\"sub\":\"ana\",\"iss\":\"backend-turnos\","
                            + "\"iat\":1795860000,\"exp\":1795863600,"
                            + "\"publicId\":\"a43d7a0b-fec6-4f3a-98c6-d2e283194bd9\","
                            + "\"authorities\":[\"ROLE_USER\"]}"));
            turnos.start();
            TurnosOpaqueTokenIntrospector introspector = new TurnosOpaqueTokenIntrospector(
                    new AuthIntrospectionProperties(turnos.url("/api/internal/auth/introspect").toString(),
                            "catalogo", "internal-secret", 1000, 1500));

            var principal = introspector.introspect("token-value");

            assertThat(principal.getName()).isEqualTo("ana");
            assertThat(principal.getAuthorities()).extracting("authority").containsExactly("ROLE_USER");
            Object issuedAt = principal.getAttribute("iat");
            Object expiresAt = principal.getAttribute("exp");
            assertThat(issuedAt).isEqualTo(Instant.ofEpochSecond(1795860000));
            assertThat(expiresAt).isEqualTo(Instant.ofEpochSecond(1795863600));
            var request = turnos.takeRequest();
            assertThat(request.getPath()).isEqualTo("/api/internal/auth/introspect");
            assertThat(request.getHeader("Authorization")).isEqualTo("Basic " + Base64.getEncoder()
                    .encodeToString("catalogo:internal-secret".getBytes(StandardCharsets.UTF_8)));
            assertThat(request.getBody().readUtf8()).contains("token=token-value");
        }
    }

    @Test
    void rejectsInactiveTokenReturnedByTurnos() throws Exception {
        try (MockWebServer turnos = new MockWebServer()) {
            turnos.enqueue(new MockResponse().setHeader("Content-Type", "application/json")
                    .setBody("{\"active\":false}"));
            turnos.start();
            TurnosOpaqueTokenIntrospector introspector = new TurnosOpaqueTokenIntrospector(
                    new AuthIntrospectionProperties(turnos.url("/api/internal/auth/introspect").toString(),
                            "catalogo", "internal-secret", 1000, 1500));

            assertThatThrownBy(() -> introspector.introspect("expired-token"))
                    .isInstanceOf(BadOpaqueTokenException.class);
        }
    }

    @Test
    void mapsTurnosUnauthorizedResponseToAuthenticationFailureInsteadOfServerError() throws Exception {
        try (MockWebServer turnos = new MockWebServer()) {
            turnos.enqueue(new MockResponse().setResponseCode(401));
            turnos.start();
            TurnosOpaqueTokenIntrospector introspector = new TurnosOpaqueTokenIntrospector(
                    new AuthIntrospectionProperties(turnos.url("/api/internal/auth/introspect").toString(),
                            "catalogo", "internal-secret", 1000, 1500));

            assertThatThrownBy(() -> introspector.introspect("user-token"))
                    .isInstanceOf(BadOpaqueTokenException.class);
        }
    }
}
