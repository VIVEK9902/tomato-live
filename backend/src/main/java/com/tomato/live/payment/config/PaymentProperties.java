package com.tomato.live.payment.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tomato.payments")
public record PaymentProperties(
        String webhookSecret,
        long toleranceSeconds
) {
    public String validatedWebhookSecret() {
        if (webhookSecret == null || webhookSecret.isBlank()) {
            throw new IllegalStateException(
                    "PAYMENT_WEBHOOK_SECRET must be configured before starting the service."
            );
        }
        return webhookSecret;
    }

    public long validatedToleranceSeconds() {
        if (toleranceSeconds <= 0 || toleranceSeconds > 3600L) {
            throw new IllegalStateException(
                    "PAYMENT_WEBHOOK_TOLERANCE_SECONDS must be between 1 and 3600 seconds."
            );
        }
        return toleranceSeconds;
    }
}
