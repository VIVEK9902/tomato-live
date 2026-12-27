package com.tomato.live.order.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.tomato.live.order.model.Order;
import com.tomato.live.tracking.model.EtaResult;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;

@Schema(name = "OrderResponse", description = "Authoritative order snapshot (no outer wrapper).")
public record OrderResponse(
        @Schema(description = "Order UUID string", example = "33333333-3333-4333-8333-333333333333")
        String id,
        @Schema(description = "Lifecycle status", allowableValues = {"PLACED", "ACCEPTED", "READY", "PICKED_UP", "DELIVERED", "CANCELLED"}, example = "PLACED")
        String status,
        @Schema(description = "Exact order total (2 decimals)", example = "250.00")
        BigDecimal total,
        @Schema(description = "Separate payment state derived from paid_at", allowableValues = {"PENDING", "PAID"}, example = "PENDING")
        String payment_status,
        @Schema(description = "Owning customer UUID string")
        String customer_id,
        @Schema(description = "Owning restaurant UUID string")
        String restaurant_id,
        @Schema(description = "Assigned rider UUID string, or null before assignment")
        String assigned_rider_id,
        @Schema(description = "Snapshotted pickup coordinates")
        LocationDto pickup_location,
        @Schema(description = "Snapshotted delivery coordinates")
        LocationDto delivery_location,
        Instant created_at,
        Instant updated_at,
        Instant paid_at,
        Instant accepted_at,
        Instant ready_at,
        Instant picked_up_at,
        Instant delivered_at,
        Instant cancelled_at,
        String cancellation_reason,
        long version,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        Long eta_seconds,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        Boolean eta_available,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        Instant estimated_delivery_at,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        String eta_unavailable_reason
) {
    public static OrderResponse from(Order order) {
        return fromWithEta(order, null);
    }

    public static OrderResponse fromWithEta(Order order, EtaResult eta) {
        return new OrderResponse(
                order.id().toString(),
                order.status().name(),
                order.total().setScale(2, RoundingMode.HALF_UP),
                order.paymentStatus(),
                order.customerId().toString(),
                order.restaurantId().toString(),
                order.assignedRiderId() == null ? null : order.assignedRiderId().toString(),
                new LocationDto(order.pickupLatitude(), order.pickupLongitude()),
                new LocationDto(order.deliveryLatitude(), order.deliveryLongitude()),
                order.createdAt(),
                order.updatedAt(),
                order.paidAt(),
                order.acceptedAt(),
                order.readyAt(),
                order.pickedUpAt(),
                order.deliveredAt(),
                order.cancelledAt(),
                order.cancellationReason(),
                order.version(),
                eta == null ? null : eta.etaSeconds(),
                eta == null ? null : eta.etaAvailable(),
                eta == null ? null : eta.estimatedDeliveryAt(),
                eta == null ? null : eta.unavailableReason()
        );
    }
}
