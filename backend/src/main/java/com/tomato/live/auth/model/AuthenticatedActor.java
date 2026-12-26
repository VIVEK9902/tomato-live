package com.tomato.live.auth.model;

import com.tomato.live.actor.model.ActorRole;

import java.util.UUID;

public record AuthenticatedActor(UUID id, ActorRole role, String displayName, Integer capacity) {
}
