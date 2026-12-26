package com.tomato.live.auth.security;

import com.tomato.live.actor.model.ActorRole;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;
import java.util.UUID;

/**
 * Validates required Tomato Live claims beyond signature, expiry, and issuer:
 * audience, UUID subject, known ActorRole, issued-at, and unique token ID (jti).
 */
public class ActorJwtValidator implements OAuth2TokenValidator<Jwt> {

    private static final OAuth2Error INVALID_TOKEN =
            new OAuth2Error("invalid_token", "Required JWT claim is missing or invalid", null);

    private final String expectedAudience;

    public ActorJwtValidator(String expectedAudience) {
        this.expectedAudience = expectedAudience;
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        List<String> audience = jwt.getAudience();
        if (audience == null || !audience.contains(expectedAudience)) {
            return OAuth2TokenValidatorResult.failure(INVALID_TOKEN);
        }

        String subject = jwt.getSubject();
        if (subject == null || subject.isBlank()) {
            return OAuth2TokenValidatorResult.failure(INVALID_TOKEN);
        }
        try {
            UUID.fromString(subject);
        } catch (IllegalArgumentException ex) {
            return OAuth2TokenValidatorResult.failure(INVALID_TOKEN);
        }

        String roleClaim = jwt.getClaimAsString("role");
        if (ActorRole.fromClaim(roleClaim).isEmpty()) {
            return OAuth2TokenValidatorResult.failure(INVALID_TOKEN);
        }

        if (jwt.getIssuedAt() == null) {
            return OAuth2TokenValidatorResult.failure(INVALID_TOKEN);
        }

        String jti = jwt.getId();
        if (jti == null || jti.isBlank()) {
            return OAuth2TokenValidatorResult.failure(INVALID_TOKEN);
        }

        return OAuth2TokenValidatorResult.success();
    }
}
