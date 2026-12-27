package com.tomato.live.dispatch.event;

import com.tomato.live.order.model.OrderStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * Published strictly after an order status transition commits (Phase 09 SSE hook).
 */
public record OrderStatusChangedEvent(
        UUID orderId,
        OrderStatus previousStatus,
        OrderStatus newStatus,
        UUID assignedRiderId,
        long version,
        Instant updatedAt
) {
}
