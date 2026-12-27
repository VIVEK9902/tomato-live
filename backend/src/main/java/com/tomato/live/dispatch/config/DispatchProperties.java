package com.tomato.live.dispatch.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tomato.dispatch")
public record DispatchProperties(
        boolean enabled,
        long pollIntervalMs,
        int batchSize,
        int workerThreads,
        int leaseSeconds,
        double searchRadiusKm,
        int offerTtlSeconds,
        long noRiderBackoffMinMs,
        long noRiderBackoffMaxMs,
        long roundCooldownMs,
        int riderOfflineSeconds
) {
}
