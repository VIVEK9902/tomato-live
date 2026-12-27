package com.tomato.live.payment.config;

import com.tomato.live.payment.security.WebhookSignatureVerifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
@EnableConfigurationProperties(PaymentProperties.class)
public class PaymentConfig {

    @Bean
    public WebhookSignatureVerifier webhookSignatureVerifier(PaymentProperties properties) {
        return new WebhookSignatureVerifier(
                properties.validatedWebhookSecret(),
                properties.validatedToleranceSeconds(),
                Clock.systemUTC()
        );
    }
}
