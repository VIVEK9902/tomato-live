package com.tomato.live.tracking.model;

import java.time.Instant;

public record EtaResult(
        Long etaSeconds,
        boolean etaAvailable,
        Instant estimatedDeliveryAt,
        String unavailableReason
) {
    public static EtaResult unavailable(String reason) {
        return new EtaResult(null, false, null, reason);
    }

    public static EtaResult delivered(Instant deliveredAt) {
        return new EtaResult(0L, true, deliveredAt, null);
    }
}
