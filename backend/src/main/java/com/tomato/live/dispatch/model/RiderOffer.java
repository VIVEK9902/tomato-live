package com.tomato.live.dispatch.model;

import java.time.Instant;
import java.util.UUID;

public record RiderOffer(
        UUID id,
        UUID orderId,
        UUID riderId,
        OfferStatus status,
        int dispatchRound,
        Instant offeredAt,
        Instant expiresAt,
        Instant acceptedAt,
        Instant expiredAt,
        Instant cancelledAt,
        Double distanceMeters
) {
}
