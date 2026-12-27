package com.tomato.live.rider.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tomato.rider")
public record RiderLocationProperties(
        long offlineThresholdSeconds,
        long cleanupIntervalMs,
        int cleanupBatchSize,
        double defaultSearchRadiusKm,
        long snapshotTtlSeconds,
        boolean cleanupEnabled
) {
    public long offlineThresholdMillis() {
        return offlineThresholdSeconds * 1000L;
    }
}
