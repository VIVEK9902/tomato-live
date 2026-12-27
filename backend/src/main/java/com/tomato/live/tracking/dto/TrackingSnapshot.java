package com.tomato.live.tracking.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(name = "TrackingSnapshot", description = "Authoritative order tracking snapshot delivered over Server-Sent Events.")
public record TrackingSnapshot(
        String order_id,
        String status,
        long order_version,
        String rider_id,
        RiderCoords rider_location,
        Boolean rider_online,
        boolean location_stale,
        Long eta_seconds,
        Instant estimated_delivery_at,
        boolean eta_available,
        String eta_unavailable_reason,
        Instant event_time
) {
    @Schema(name = "TrackedRiderLocation")
    public record RiderCoords(
            double lat,
            double lng,
            Instant updated_at
    ) {
    }
}
