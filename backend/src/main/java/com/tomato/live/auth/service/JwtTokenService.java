package com.tomato.live.auth.service;

import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.auth.config.JwtProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class JwtTokenService {

    public record IssuedToken(String token, Instant expiresAt) {
    }

    private final JwtEncoder jwtEncoder;
    private final String issuer;
    private final String audience;
    private final long defaultTtlSeconds;
    private final Clock clock;

    @Autowired
    public JwtTokenService(JwtEncoder jwtEncoder, JwtProperties properties) {
        this(jwtEncoder, properties, Clock.systemUTC());
    }

    JwtTokenService(JwtEncoder jwtEncoder, JwtProperties properties, Clock clock) {
        this.jwtEncoder = jwtEncoder;
        this.issuer = properties.validatedIssuer();
        this.audience = properties.validatedAudience();
        this.defaultTtlSeconds = properties.validatedTtlSeconds();
        this.clock = clock;
    }

    public String issueToken(UUID actorId, ActorRole role) {
        return issueToken(actorId, role, defaultTtlSeconds).token();
    }

    public IssuedToken issueToken(UUID actorId, ActorRole role, long ttlSeconds) {
        if (actorId == null || role == null) {
            throw new IllegalArgumentException("actorId and role are required");
        }
        if (ttlSeconds <= 0) {
            throw new IllegalArgumentException("ttlSeconds must be positive");
        }
        Instant issuedAt = clock.instant();
        Instant expiresAt = issuedAt.plusSeconds(ttlSeconds);

        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .audience(List.of(audience))
                .subject(actorId.toString())
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .id(UUID.randomUUID().toString())
                .claim("role", role.name())
                .build();

        String encoded = jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new IssuedToken(encoded, expiresAt);
    }
}
