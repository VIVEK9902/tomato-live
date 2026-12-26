package com.tomato.live.auth.controller;

import com.tomato.live.auth.dto.MeResponse;
import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.auth.security.CurrentActor;
import com.tomato.live.common.error.ApiErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@Tag(name = "Authentication", description = "Bearer JWT identity verification")
public class AuthController {

    private final CurrentActor currentActor;

    public AuthController(CurrentActor currentActor) {
        this.currentActor = currentActor;
    }

    @GetMapping("/me")
    @Operation(
            summary = "Current authenticated actor",
            description = "Returns the authenticated actor's ID, role, display_name, and (for RIDER actors) capacity. Derived strictly from the verified JWT."
    )
    @SecurityRequirement(name = "bearerAuth")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Authenticated actor details"),
            @ApiResponse(
                    responseCode = "401",
                    description = "Missing, malformed, expired, invalid, or disabled actor token",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiErrorResponse.class),
                            examples = @ExampleObject(value = "{\"error\":{\"code\":\"UNAUTHORIZED\",\"message\":\"Authentication required\",\"request_id\":\"req-123\"}}")
                    )
            )
    })
    public MeResponse me() {
        AuthenticatedActor actor = currentActor.requireActor();
        return new MeResponse(
                actor.id().toString(),
                actor.role().name(),
                actor.displayName(),
                actor.capacity()
        );
    }
}
