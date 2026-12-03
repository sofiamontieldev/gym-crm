package com.epam.gymcrm.security;

public record JwtToken(String value, long expiresInSeconds) {
}
