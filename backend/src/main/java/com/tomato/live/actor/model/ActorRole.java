package com.tomato.live.actor.model;

import java.util.Optional;

public enum ActorRole {
    CUSTOMER,
    RESTAURANT,
    RIDER,
    ADMIN;

    public String authority() {
        return "ROLE_" + name();
    }

    public static Optional<ActorRole> fromClaim(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        return switch (value) {
            case "CUSTOMER" -> Optional.of(CUSTOMER);
            case "RESTAURANT" -> Optional.of(RESTAURANT);
            case "RIDER" -> Optional.of(RIDER);
            case "ADMIN" -> Optional.of(ADMIN);
            default -> Optional.empty();
        };
    }
}
