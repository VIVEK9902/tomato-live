package com.tomato.live.support.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tomato.delay")
public record DelaySlaProperties(
        long paymentWaitThresholdSeconds,
        long restaurantAcceptanceThresholdSeconds,
        long preparationThresholdSeconds,
        long dispatchDelayThresholdSeconds,
        long pickupDelayThresholdSeconds,
        long inTransitDelayThresholdSeconds,
        int adminMaxScanLimit
) {
    public void validate() {
        if (paymentWaitThresholdSeconds <= 0) {
            throw new IllegalStateException("PAYMENT_WAIT_THRESHOLD_SECONDS must be positive");
        }
        if (restaurantAcceptanceThresholdSeconds <= 0) {
            throw new IllegalStateException("RESTAURANT_ACCEPTANCE_THRESHOLD_SECONDS must be positive");
        }
        if (preparationThresholdSeconds <= 0) {
            throw new IllegalStateException("PREPARATION_THRESHOLD_SECONDS must be positive");
        }
        if (dispatchDelayThresholdSeconds <= 0) {
            throw new IllegalStateException("DISPATCH_DELAY_THRESHOLD_SECONDS must be positive");
        }
        if (pickupDelayThresholdSeconds <= 0) {
            throw new IllegalStateException("PICKUP_DELAY_THRESHOLD_SECONDS must be positive");
        }
        if (inTransitDelayThresholdSeconds <= 0) {
            throw new IllegalStateException("IN_TRANSIT_DELAY_THRESHOLD_SECONDS must be positive");
        }
        if (adminMaxScanLimit <= 0 || adminMaxScanLimit > 5000) {
            throw new IllegalStateException("DELAY_ADMIN_MAX_SCAN_LIMIT must be between 1 and 5000");
        }
    }
}
