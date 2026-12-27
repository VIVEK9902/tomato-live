package com.tomato.live.tracking.controller;

import com.tomato.live.auth.security.CurrentActor;
import com.tomato.live.common.error.ApiErrorResponse;
import com.tomato.live.tracking.service.TrackingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Tracking", description = "Authenticated Server-Sent Events (SSE) live order tracking and dynamic ETA")
public class TrackingController {

    private final CurrentActor currentActor;
    private final TrackingService trackingService;

    public TrackingController(CurrentActor currentActor, TrackingService trackingService) {
        this.currentActor = currentActor;
        this.trackingService = trackingService;
    }

    @GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(
            summary = "Stream live order tracking (SSE)",
            description = "Opens an authenticated text/event-stream for the owning CUSTOMER only. Immediately emits event `snapshot`, followed by `status`, `rider_assigned`, `location`, `rider_offline`, `rider_online`, and terminal `delivered`/`cancelled` events (with `: heartbeat` comments every 15s). Reconnecting delivers a fresh authoritative snapshot (no historical ping replay). Test via: `curl.exe -N -H \"Authorization: Bearer <TOKEN>\" -H \"Accept: text/event-stream\" http://127.0.0.1:9090/api/orders/{id}/track`"
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "SSE stream opened (text/event-stream)"),
            @ApiResponse(responseCode = "401", description = "Authentication required",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Only CUSTOMER actors may use this tracking stream",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Order not found or owned by another customer",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public SseEmitter trackOrder(@PathVariable("id") UUID orderId, HttpServletResponse response) {
        // Authorize strictly BEFORE setting streaming headers or creating SseEmitter.
        var actor = currentActor.requireActor();
        var authOrder = trackingService.authorize(actor, orderId);
        // Set streaming headers BEFORE starting the background SSE delivery executor
        // so Tomcat's non-thread-safe MimeHeaders are never mutated concurrently.
        response.setHeader("Cache-Control", "no-cache, no-transform");
        response.setHeader("X-Accel-Buffering", "no");
        return trackingService.subscribeAuthorized(actor, authOrder, extractJwtExpiry());
    }

    private Instant extractJwtExpiry() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwtAuth) {
            return jwtAuth.getToken().getExpiresAt();
        }
        return null;
    }
}
