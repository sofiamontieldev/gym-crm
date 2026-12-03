package com.epam.gymcrm.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

@ConfigurationProperties(prefix = "gym.security")
public record GymSecurityProperties(Jwt jwt, Cors cors) {

    public GymSecurityProperties {
        if (jwt == null) {
            throw new IllegalArgumentException("gym.security.jwt configuration is required");
        }
        cors = cors == null ? new Cors(List.of()) : cors;
    }

    public record Jwt(String issuer, String audience, Duration ttl, String secret) {

        public Jwt {
            requireText(issuer, "gym.security.jwt.issuer");
            requireText(audience, "gym.security.jwt.audience");
            requireText(secret, "gym.security.jwt.secret");
            if (ttl == null || ttl.isZero() || ttl.isNegative()) {
                throw new IllegalArgumentException("gym.security.jwt.ttl must be positive");
            }
        }
    }

    public record Cors(List<String> allowedOrigins) {

        public Cors {
            allowedOrigins = allowedOrigins == null
                    ? List.of()
                    : allowedOrigins.stream()
                            .filter(origin -> origin != null && !origin.isBlank())
                            .map(String::trim)
                            .toList();
            if (allowedOrigins.contains("*")) {
                throw new IllegalArgumentException(
                        "gym.security.cors.allowed-origins must be an explicit allowlist");
            }
        }
    }

    private static void requireText(String value, String property) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(property + " must not be blank");
        }
    }
}
