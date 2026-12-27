package com.tomato.live.rider.model;

import java.time.Instant;
import java.util.UUID;

public record NearbyRider(
        UUID riderId,
        double lat,
        double lng,
        double distanceMeters,
        Instant lastSeenAt
) {
}
