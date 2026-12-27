package com.tomato.live.payment.security;

import com.tomato.live.common.error.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookSignatureVerifierTest {

    private static final Instant FIXED_NOW = Instant.ofEpochSecond(1_750_000_000L);
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    private final String secret = randomSecret();
    private final WebhookSignatureVerifier verifier = new WebhookSignatureVerifier(secret, 300, FIXED_CLOCK);

    @Test
    void acceptsValidSignatureIncludingUtf8Payload() {
        byte[] body = "{\"id\":\"evt_1\",\"note\":\"café-🌶\"}".getBytes(StandardCharsets.UTF_8);
        String header = sign(secret, FIXED_NOW.getEpochSecond(), body);
        assertThatCode(() -> verifier.verify(header, body)).doesNotThrowAnyException();
    }

    @Test
    void rejectsIncorrectWrongSecretAndTamperedPayloads() {
        byte[] body = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\",\"data\":{\"amount\":250.00}}".getBytes(StandardCharsets.UTF_8);
        long ts = FIXED_NOW.getEpochSecond();
        String validHeader = sign(secret, ts, body);

        assertRejected(sign(randomSecret(), ts, body), body);
        assertRejected("t=" + ts + ",v1=" + "0".repeat(64), body);

        // Whitespace change after signing
        byte[] whitespaceChanged = "{\"id\":\"evt_1\", \"type\":\"payment.succeeded\",\"data\":{\"amount\":250.00}}".getBytes(StandardCharsets.UTF_8);
        assertRejected(validHeader, whitespaceChanged);

        // Amount change after signing
        byte[] amountChanged = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\",\"data\":{\"amount\":250.01}}".getBytes(StandardCharsets.UTF_8);
        assertRejected(validHeader, amountChanged);
    }

    @Test
    void rejectsMissingMalformedDuplicateAndInvalidHexHeaders() {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        long ts = FIXED_NOW.getEpochSecond();
        String sigHex = hmacHex(secret, ts, body);

        assertRejected(null, body);
        assertRejected("   ", body);
        assertRejected("t=" + ts, body);
        assertRejected("v1=" + sigHex, body);
        assertRejected("t=" + ts + ",t=" + ts + ",v1=" + sigHex, body);
        assertRejected("t=" + ts + ",v1=" + sigHex + ",v1=" + sigHex, body);
        assertRejected("t=" + ts + ",v1=" + "z".repeat(64), body);
        assertRejected("t=" + ts + ",v1=" + sigHex.substring(0, 62), body);
        assertRejected("t=abc,v1=" + sigHex, body);
        assertRejected("t=9999999999999999999999999,v1=" + sigHex, body);
        assertRejected("t=" + ts + ",v1=" + sigHex + ",extra=1", body);
        assertRejected("t=" + ts + ",v1=" + sigHex + ",", body);
    }

    @Test
    void rejectsExpiredAndFutureTimestampsBeyondTolerance() {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        long now = FIXED_NOW.getEpochSecond();

        assertThatCode(() -> verifier.verify(sign(secret, now - 300, body), body)).doesNotThrowAnyException();
        assertThatCode(() -> verifier.verify(sign(secret, now + 300, body), body)).doesNotThrowAnyException();

        assertRejected(sign(secret, now - 301, body), body);
        assertRejected(sign(secret, now + 301, body), body);
    }

    private void assertRejected(String header, byte[] body) {
        assertThatThrownBy(() -> verifier.verify(header, body))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
                    assertThat(api.getCode()).isEqualTo("INVALID_SIGNATURE");
                });
    }

    static String sign(String secret, long ts, byte[] body) {
        return "t=" + ts + ",v1=" + hmacHex(secret, ts, body);
    }

    private static String hmacHex(String secret, long ts, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update(String.valueOf(ts).getBytes(StandardCharsets.US_ASCII));
            mac.update((byte) '.');
            mac.update(body);
            return HexFormat.of().formatHex(mac.doFinal());
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    private static String randomSecret() {
        byte[] b = new byte[24];
        new SecureRandom().nextBytes(b);
        return HexFormat.of().formatHex(b);
    }
}
