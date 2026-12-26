package com.tomato.live.auth.config;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.nimbusds.jwt.SignedJWT;
import com.tomato.live.auth.security.ActorJwtValidator;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import javax.crypto.SecretKey;
import java.text.ParseException;
import java.time.Duration;

@Configuration
@EnableConfigurationProperties(JwtProperties.class)
public class JwtConfig {

    @Bean
    public SecretKey jwtSecretKey(JwtProperties properties) {
        // Validate issuer, audience, TTL, and key strength eagerly at startup.
        properties.validatedIssuer();
        properties.validatedAudience();
        properties.validatedTtlSeconds();
        return properties.decodedSecretKey();
    }

    @Bean
    public JwtEncoder jwtEncoder(SecretKey jwtSecretKey) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(jwtSecretKey));
    }

    @Bean
    public JwtDecoder jwtDecoder(SecretKey jwtSecretKey, JwtProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(jwtSecretKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();

        OAuth2TokenValidator<Jwt> validator = new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(Duration.ofSeconds(30)),
                new JwtIssuerValidator(properties.validatedIssuer()),
                new ActorJwtValidator(properties.validatedAudience())
        );
        decoder.setJwtValidator(validator);
        return token -> {
            Jwt jwt = decoder.decode(token);
            // Spring's NimbusJwtDecoder synthesizes 'iat' = exp - 1s when omitted;
            // explicitly require 'iat' and 'exp' in the verified signed payload.
            try {
                SignedJWT parsed = SignedJWT.parse(token);
                if (parsed.getJWTClaimsSet().getIssueTime() == null
                        || parsed.getJWTClaimsSet().getExpirationTime() == null) {
                    throw new BadJwtException("Required JWT claim is missing");
                }
            } catch (ParseException ex) {
                throw new BadJwtException("Malformed JWT", ex);
            }
            return jwt;
        };
    }
}
