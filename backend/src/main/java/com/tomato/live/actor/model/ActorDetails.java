package com.tomato.live.actor.model;

import java.util.UUID;

public record ActorDetails(
        UUID id,
        ActorRole role,
        String displayName,
        boolean active,
        Integer capacity
) {
}
