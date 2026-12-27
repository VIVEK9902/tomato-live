package com.tomato.live.rider.model;

import java.time.Instant;
import java.util.UUID;

public record RiderLocationSnapshot(
        UUID riderId,
        double lat,
        double lng,
        Instant updatedAt,
        boolean online
) {
}
