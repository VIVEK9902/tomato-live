package com.tomato.live.tracking.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tomato.tracking")
public record TrackingProperties(
        long sseTimeoutMs,
        long heartbeatIntervalMs,
        long reconcileIntervalMs,
        int maxSubscribersTotal,
        int maxSubscribersPerOrder,
        int deliveryThreads,
        int deliveryQueueCapacity,
        double etaAverageSpeedKmph,
        double etaRoadDistanceFactor,
        int etaPickupHandlingSeconds,
        boolean schedulerEnabled
) {
    public void validate() {
        if (sseTimeoutMs <= 0) {
            throw new IllegalStateException("SSE_ASYNC_TIMEOUT_MS must be positive");
        }
        if (heartbeatIntervalMs <= 0) {
            throw new IllegalStateException("SSE_HEARTBEAT_INTERVAL_MS must be positive");
        }
        if (reconcileIntervalMs <= 0) {
            throw new IllegalStateException("SSE_RECONCILE_INTERVAL_MS must be positive");
        }
        if (!Double.isFinite(etaAverageSpeedKmph) || etaAverageSpeedKmph <= 0.0) {
            throw new IllegalStateException("ETA_AVERAGE_SPEED_KMPH must be positive");
        }
        if (!Double.isFinite(etaRoadDistanceFactor) || etaRoadDistanceFactor < 1.0) {
            throw new IllegalStateException("ETA_ROAD_DISTANCE_FACTOR must be >= 1.0");
        }
        if (etaPickupHandlingSeconds < 0) {
            throw new IllegalStateException("ETA_PICKUP_HANDLING_SECONDS must be non-negative");
        }
    }
}
