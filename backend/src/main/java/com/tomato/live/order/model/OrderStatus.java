package com.tomato.live.order.model;

import java.util.Optional;

public enum OrderStatus {
    PLACED,
    ACCEPTED,
    READY,
    PICKED_UP,
    DELIVERED,
    CANCELLED;

    public boolean isTerminal() {
        return this == DELIVERED || this == CANCELLED;
    }

    public static Optional<OrderStatus> fromValue(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        return switch (value) {
            case "PLACED" -> Optional.of(PLACED);
            case "ACCEPTED" -> Optional.of(ACCEPTED);
            case "READY" -> Optional.of(READY);
            case "PICKED_UP" -> Optional.of(PICKED_UP);
            case "DELIVERED" -> Optional.of(DELIVERED);
            case "CANCELLED" -> Optional.of(CANCELLED);
            default -> Optional.empty();
        };
    }
}
