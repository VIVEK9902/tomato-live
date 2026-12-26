package com.tomato.live.auth.security;

import com.tomato.live.actor.model.ActorDetails;
import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.actor.repository.ActorRepository;
import com.tomato.live.auth.model.AuthenticatedActor;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Converts a cryptographically validated JWT into an authenticated principal,
 * enforcing that the actor exists, is active, and still holds the claimed role.
 */
@Component
public class JwtRoleAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final ActorRepository actorRepository;

    public JwtRoleAuthenticationConverter(ActorRepository actorRepository) {
        this.actorRepository = actorRepository;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        UUID actorId;
        try {
            actorId = UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new BadCredentialsException("Invalid subject claim");
        }

        ActorRole tokenRole = ActorRole.fromClaim(jwt.getClaimAsString("role"))
                .orElseThrow(() -> new BadCredentialsException("Unsupported role claim"));

        ActorDetails actor = actorRepository.findDetailsById(actorId)
                .orElseThrow(() -> new BadCredentialsException("Actor not found"));

        if (!actor.active()) {
            throw new BadCredentialsException("Actor is disabled");
        }

        if (actor.role() != tokenRole) {
            throw new BadCredentialsException("Token role does not match actor");
        }

        List<GrantedAuthority> authorities = List.of(new SimpleGrantedAuthority(actor.role().authority()));
        JwtAuthenticationToken authentication = new JwtAuthenticationToken(jwt, authorities, actor.id().toString());
        authentication.setDetails(new AuthenticatedActor(actor.id(), actor.role(), actor.displayName(), actor.capacity()));
        return authentication;
    }
}
