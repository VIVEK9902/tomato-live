package com.tomato.live.payment.security;

import com.tomato.live.common.error.ApiException;
import org.springframework.http.HttpStatus;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * Verifies raw-body HMAC-SHA256 webhook signatures:
 *   X-Signature: t=<unix seconds>,v1=<64-char hex HMAC-SHA256(secret, "<t>.<raw body>")>
 * Never logs raw headers, bodies, expected signatures, or secret material.
 */
public class WebhookSignatureVerifier {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final Pattern STRICT_TIMESTAMP = Pattern.compile("^[0-9]{1,18}$");
    private static final Pattern STRICT_HEX_SHA256 = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final HexFormat HEX = HexFormat.of();

    private final byte[] secretBytes;
    private final long toleranceSeconds;
    private final Clock clock;

    public WebhookSignatureVerifier(String webhookSecret, long toleranceSeconds, Clock clock) {
        if (webhookSecret == null || webhookSecret.isBlank()) {
            throw new IllegalStateException("PAYMENT_WEBHOOK_SECRET must not be blank");
        }
        if (toleranceSeconds <= 0) {
            throw new IllegalStateException("toleranceSeconds must be positive");
        }
        this.secretBytes = webhookSecret.getBytes(StandardCharsets.UTF_8);
        this.toleranceSeconds = toleranceSeconds;
        this.clock = clock;
    }

    public void verify(String signatureHeader, byte[] rawBody) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw invalidSignature();
        }
        if (rawBody == null) {
            throw invalidSignature();
        }

        String timestampRaw = null;
        String v1Hex = null;

        String[] parts = signatureHeader.split(",", -1);
        for (String rawPart : parts) {
            String part = rawPart.trim();
            if (part.isEmpty()) {
                throw invalidSignature();
            }
            int eq = part.indexOf('=');
            if (eq <= 0 || eq == part.length() - 1) {
                throw invalidSignature();
            }
            String key = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();

            if ("t".equals(key)) {
                if (timestampRaw != null) {
                    throw invalidSignature(); // duplicate timestamp parameter
                }
                timestampRaw = value;
            } else if ("v1".equals(key)) {
                if (v1Hex != null) {
                    throw invalidSignature(); // duplicate v1 signature parameter
                }
                v1Hex = value;
            } else {
                throw invalidSignature();
            }
        }

        if (timestampRaw == null || v1Hex == null) {
            throw invalidSignature();
        }
        if (!STRICT_TIMESTAMP.matcher(timestampRaw).matches()) {
            throw invalidSignature();
        }
        if (!STRICT_HEX_SHA256.matcher(v1Hex).matches()) {
            throw invalidSignature();
        }

        long timestampSeconds;
        try {
            timestampSeconds = Long.parseLong(timestampRaw);
        } catch (NumberFormatException ex) {
            throw invalidSignature();
        }

        long nowSeconds = clock.instant().getEpochSecond();
        if (timestampSeconds < nowSeconds - toleranceSeconds
                || timestampSeconds > nowSeconds + toleranceSeconds) {
            throw invalidSignature();
        }

        byte[] receivedMac = HEX.parseHex(v1Hex);
        byte[] expectedMac = computeHmac(timestampRaw, rawBody);

        if (!MessageDigest.isEqual(expectedMac, receivedMac)) {
            throw invalidSignature();
        }
    }

    private byte[] computeHmac(String timestampRaw, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secretBytes, HMAC_ALGORITHM));
            mac.update(timestampRaw.getBytes(StandardCharsets.US_ASCII));
            mac.update((byte) '.');
            mac.update(rawBody);
            return mac.doFinal();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to initialize HMAC-SHA256", ex);
        }
    }

    private ApiException invalidSignature() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE", "Invalid webhook signature");
    }
}
