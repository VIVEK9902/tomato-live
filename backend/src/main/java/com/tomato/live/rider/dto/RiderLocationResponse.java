package com.tomato.live.rider.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(name = "RiderLocationResponse", description = "Accepted rider location snapshot stamped with server receipt time.")
public record RiderLocationResponse(
        String rider_id,
        double lat,
        double lng,
        boolean online,
        Instant updated_at
) {
}
