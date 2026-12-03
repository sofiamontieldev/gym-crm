package com.epam.gymcrm.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GymSecurityPropertiesTest {

    @Test
    void normalizesConfiguredCorsOrigins() {
        GymSecurityProperties properties = new GymSecurityProperties(
                validJwt(),
                new GymSecurityProperties.Cors(List.of(
                        " http://localhost:3000 ", "", "https://gym.example")));

        assertEquals(
                List.of("http://localhost:3000", "https://gym.example"),
                properties.cors().allowedOrigins());
    }

    @Test
    void rejectsWildcardCorsOrigin() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new GymSecurityProperties.Cors(List.of("*")));
    }

    @Test
    void rejectsNonPositiveTokenLifetime() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new GymSecurityProperties.Jwt(
                        "gym-crm", "gym-crm-api", Duration.ZERO, "secret"));
    }

    private static GymSecurityProperties.Jwt validJwt() {
        return new GymSecurityProperties.Jwt(
                "gym-crm", "gym-crm-api", Duration.ofMinutes(30), "secret");
    }
}
