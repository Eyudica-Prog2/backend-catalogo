package ar.edu.um.turnos.catalog.shared.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.auth.introspection")
public record AuthIntrospectionProperties(
        @NotBlank String uri,
        @NotBlank String clientId,
        @NotBlank String clientSecret,
        @Min(1) long connectTimeoutMs,
        @Min(1) long readTimeoutMs) {
}
