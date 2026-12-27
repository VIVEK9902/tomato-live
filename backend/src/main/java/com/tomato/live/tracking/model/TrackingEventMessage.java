package com.tomato.live.tracking.model;

import com.tomato.live.tracking.dto.TrackingSnapshot;

public record TrackingEventMessage(
        String eventName,
        String eventId,
        TrackingSnapshot payload,
        boolean terminal,
        boolean coalescibleLocation
) {
}
