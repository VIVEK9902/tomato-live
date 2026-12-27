package com.tomato.live.order.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record Order(
        UUID id,
        UUID customerId,
        UUID restaurantId,
        UUID assignedRiderId,
        OrderStatus status,
        BigDecimal total,
        Instant paidAt,
        double pickupLatitude,
        double pickupLongitude,
        double deliveryLatitude,
        double deliveryLongitude,
        Instant createdAt,
        Instant updatedAt,
        Instant acceptedAt,
        Instant readyAt,
        Instant pickedUpAt,
        Instant deliveredAt,
        Instant cancelledAt,
        String cancellationReason,
        long version
) {
    public boolean isPaid() {
        return paidAt != null;
    }

    public String paymentStatus() {
        return isPaid() ? "PAID" : "PENDING";
    }
}
