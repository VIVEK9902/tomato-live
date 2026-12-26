package com.tomato.live.auth.security;

import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.common.error.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Reusable accessor for the verified current actor so controllers and services
 * never parse bearer tokens directly.
 */
@Component
public class CurrentActor {

    public AuthenticatedActor requireActor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getDetails() instanceof AuthenticatedActor actor)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required");
        }
        return actor;
    }

    public UUID actorId() {
        return requireActor().id();
    }

    public ActorRole role() {
        return requireActor().role();
    }

    public boolean hasRole(ActorRole expected) {
        return requireActor().role() == expected;
    }

    public void requireRole(ActorRole expected) {
        if (!hasRole(expected)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Insufficient role for this operation");
        }
    }

    public void requireSelfOrAdmin(UUID targetActorId) {
        AuthenticatedActor actor = requireActor();
        if (actor.role() != ActorRole.ADMIN && !actor.id().equals(targetActorId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Access denied");
        }
    }
}
