package com.tomato.live.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.util.Base64;

@ConfigurationProperties(prefix = "tomato.security")
public record JwtProperties(
        String jwtSecret,
        String jwtIssuer,
        String jwtAudience,
        long jwtTtlSeconds
) {
    private static final int MIN_SECRET_BYTES = 32;

    public SecretKey decodedSecretKey() {
        if (jwtSecret == null || jwtSecret.isBlank()) {
            throw new IllegalStateException(
                    "JWT_SECRET must be configured with a Base64-encoded key of at least 256 bits (32 bytes)."
            );
        }
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(jwtSecret.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException(
                    "JWT_SECRET must be valid standard Base64 encoding of at least 32 random bytes.",
                    ex
            );
        }
        if (keyBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "JWT_SECRET decoded key length must be at least 32 bytes (256 bits) for HS256."
            );
        }
        return new SecretKeySpec(keyBytes, "HmacSHA256");
    }

    public String validatedIssuer() {
        if (jwtIssuer == null || jwtIssuer.isBlank()) {
            throw new IllegalStateException("JWT_ISSUER must not be blank.");
        }
        return jwtIssuer.trim();
    }

    public String validatedAudience() {
        if (jwtAudience == null || jwtAudience.isBlank()) {
            throw new IllegalStateException("JWT_AUDIENCE must not be blank.");
        }
        return jwtAudience.trim();
    }

    public long validatedTtlSeconds() {
        if (jwtTtlSeconds <= 0 || jwtTtlSeconds > 604800L) {
            throw new IllegalStateException("JWT_TTL_SECONDS must be between 1 and 604800 seconds.");
        }
        return jwtTtlSeconds;
    }
}
