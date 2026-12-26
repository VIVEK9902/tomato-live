package com.tomato.live.auth.service;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.auth.config.JwtConfig;
import com.tomato.live.auth.config.JwtProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;

import javax.crypto.SecretKey;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtTokenServiceTest {

    private static final String ISSUER = "tomato-live";
    private static final String AUDIENCE = "tomato-live-api";

    private JwtProperties properties;
    private SecretKey secretKey;
    private JwtEncoder encoder;
    private JwtDecoder decoder;
    private JwtTokenService tokenService;

    @BeforeEach
    void setUp() {
        String base64Key = randomBase64Key(32);
        properties = new JwtProperties(base64Key, ISSUER, AUDIENCE, 3600);
        JwtConfig config = new JwtConfig();
        secretKey = config.jwtSecretKey(properties);
        encoder = config.jwtEncoder(secretKey);
        decoder = config.jwtDecoder(secretKey, properties);
        tokenService = new JwtTokenService(encoder, properties);
    }

    @Test
    void issuesAndVerifiesValidHs256TokenWithRequiredClaims() {
        UUID actorId = UUID.randomUUID();
        String token = tokenService.issueToken(actorId, ActorRole.CUSTOMER);

        Jwt jwt = decoder.decode(token);
        assertThat(jwt.getSubject()).isEqualTo(actorId.toString());
        assertThat(jwt.getClaimAsString("role")).isEqualTo("CUSTOMER");
        assertThat(jwt.getClaimAsString("iss")).isEqualTo(ISSUER);
        assertThat(jwt.getAudience()).containsExactly(AUDIENCE);
        assertThat(jwt.getIssuedAt()).isNotNull();
        assertThat(jwt.getExpiresAt()).isAfter(jwt.getIssuedAt());
        assertThat(jwt.getId()).isNotBlank();
    }

    @Test
    void rejectsExpiredToken() {
        Instant past = Instant.now().minusSeconds(600);
        Clock pastClock = Clock.fixed(past, ZoneOffset.UTC);
        JwtTokenService expiredIssuer = new JwtTokenService(encoder, properties, pastClock);

        String expiredToken = expiredIssuer.issueToken(UUID.randomUUID(), ActorRole.RIDER, 60).token();

        assertThatThrownBy(() -> decoder.decode(expiredToken))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsTokenSignedWithDifferentKey() {
        JwtProperties otherProps = new JwtProperties(randomBase64Key(32), ISSUER, AUDIENCE, 3600);
        JwtConfig config = new JwtConfig();
        JwtEncoder otherEncoder = config.jwtEncoder(config.jwtSecretKey(otherProps));
        JwtTokenService otherService = new JwtTokenService(otherEncoder, otherProps);

        String foreignToken = otherService.issueToken(UUID.randomUUID(), ActorRole.RESTAURANT);

        assertThatThrownBy(() -> decoder.decode(foreignToken))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsMalformedToken() {
        assertThatThrownBy(() -> decoder.decode("not.a.valid-jwt"))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsWrongIssuer() {
        JwtClaimsSet claims = baseClaimsBuilder()
                .issuer("wrong-issuer")
                .build();
        String token = encode(claims);

        assertThatThrownBy(() -> decoder.decode(token))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsWrongAudience() {
        JwtClaimsSet claims = baseClaimsBuilder()
                .audience(List.of("wrong-audience"))
                .build();
        String token = encode(claims);

        assertThatThrownBy(() -> decoder.decode(token))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsMissingRequiredClaims() {
        JwtClaimsSet missingJti = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .audience(List.of(AUDIENCE))
                .subject(UUID.randomUUID().toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .claim("role", "CUSTOMER")
                .build();
        assertThatThrownBy(() -> decoder.decode(encode(missingJti))).isInstanceOf(JwtException.class);

        // Build raw signed JWT without 'iat' (NimbusJwtEncoder auto-populates iat when omitted).
        JWTClaimsSet rawMissingIat = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .subject(UUID.randomUUID().toString())
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .jwtID(UUID.randomUUID().toString())
                .claim("role", "CUSTOMER")
                .build();
        SignedJWT signed = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), rawMissingIat);
        try {
            signed.sign(new MACSigner(secretKey.getEncoded()));
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
        String missingIatToken = signed.serialize();
        assertThatThrownBy(() -> decoder.decode(missingIatToken)).isInstanceOf(JwtException.class);

        JwtClaimsSet invalidSub = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .audience(List.of(AUDIENCE))
                .subject("not-a-uuid")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .id(UUID.randomUUID().toString())
                .claim("role", "CUSTOMER")
                .build();
        assertThatThrownBy(() -> decoder.decode(encode(invalidSub))).isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsUnsupportedRoleClaim() {
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .audience(List.of(AUDIENCE))
                .subject(UUID.randomUUID().toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .id(UUID.randomUUID().toString())
                .claim("role", "SUPERADMIN")
                .build();

        assertThatThrownBy(() -> decoder.decode(encode(claims)))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsWeakBlankAndNonBase64Secrets() {
        JwtProperties blank = new JwtProperties("   ", ISSUER, AUDIENCE, 3600);
        assertThatThrownBy(blank::decodedSecretKey).isInstanceOf(IllegalStateException.class);

        JwtProperties invalidBase64 = new JwtProperties("not-valid-base64!!!", ISSUER, AUDIENCE, 3600);
        assertThatThrownBy(invalidBase64::decodedSecretKey).isInstanceOf(IllegalStateException.class);

        JwtProperties shortKey = new JwtProperties(randomBase64Key(16), ISSUER, AUDIENCE, 3600);
        assertThatThrownBy(shortKey::decodedSecretKey).isInstanceOf(IllegalStateException.class);
    }

    private JwtClaimsSet.Builder baseClaimsBuilder() {
        return JwtClaimsSet.builder()
                .issuer(ISSUER)
                .audience(List.of(AUDIENCE))
                .subject(UUID.randomUUID().toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .id(UUID.randomUUID().toString())
                .claim("role", "CUSTOMER");
    }

    private String encode(JwtClaimsSet claims) {
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    private static String randomBase64Key(int bytes) {
        byte[] buffer = new byte[bytes];
        new SecureRandom().nextBytes(buffer);
        return Base64.getEncoder().encodeToString(buffer);
    }
}
