package com.tomato.live.actor.model;

import java.time.Instant;
import java.util.UUID;

public record Actor(
        UUID id,
        ActorRole role,
        String displayName,
        boolean active,
        Instant createdAt,
        Instant updatedAt
) {
}
