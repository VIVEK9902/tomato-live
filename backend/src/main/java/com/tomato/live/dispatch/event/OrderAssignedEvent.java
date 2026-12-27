package com.tomato.live.dispatch.event;

import java.time.Instant;
import java.util.UUID;

/**
 * Published strictly after the assignment transaction commits (Phase 09 SSE hook).
 */
public record OrderAssignedEvent(
        UUID orderId,
        UUID riderId,
        UUID offerId,
        Instant assignedAt
) {
}
