package com.tomato.live.rider.model;

import java.time.Instant;
import java.util.UUID;

/**
 * Published in-process ONLY after a rider location ping is atomically persisted in Redis.
 * Integration point for Phase 09 SSE tracking without polling PostgreSQL on every ping.
 */
public record RiderLocationUpdatedEvent(
        UUID riderId,
        double lat,
        double lng,
        Instant updatedAt
) {
}
