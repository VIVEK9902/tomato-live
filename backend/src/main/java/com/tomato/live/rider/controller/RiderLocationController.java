package com.tomato.live.rider.controller;

import com.tomato.live.actor.model.ActorRole;
import com.tomato.live.auth.model.AuthenticatedActor;
import com.tomato.live.auth.security.CurrentActor;
import com.tomato.live.common.error.ApiErrorResponse;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.common.validation.GeoValidation;
import com.tomato.live.rider.dto.RiderLocationRequest;
import com.tomato.live.rider.dto.RiderLocationResponse;
import com.tomato.live.rider.model.RiderLocationSnapshot;
import com.tomato.live.rider.service.RiderLocationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/riders")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Riders", description = "Rider location pings backed by Redis GEO and 60s presence tracking")
public class RiderLocationController {

    private final CurrentActor currentActor;
    private final RiderLocationService riderLocationService;

    public RiderLocationController(CurrentActor currentActor, RiderLocationService riderLocationService) {
        this.currentActor = currentActor;
        this.riderLocationService = riderLocationService;
    }

    @PostMapping("/{id}/location")
    @Operation(
            summary = "Update rider location",
            description = "Stores the authenticated rider's latest coordinates atomically in Redis GEO using server receipt time (Redis TIME). Only the matching RIDER actor may call this endpoint (admins cannot impersonate riders). Riders silent for 60 seconds go offline automatically."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Location recorded"),
            @ApiResponse(responseCode = "400", description = "Invalid or out-of-range coordinates (INVALID_LOCATION)",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Authentication required",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Only the matching rider may update this location (RIDER_ACCESS_DENIED)",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class),
                            examples = @ExampleObject(value = "{\"error\":{\"code\":\"RIDER_ACCESS_DENIED\",\"message\":\"Only the rider can update their own location\",\"request_id\":\"req-123\"}}"))),
            @ApiResponse(responseCode = "503", description = "Location store unavailable (LOCATION_STORE_UNAVAILABLE)",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public RiderLocationResponse updateLocation(
            @PathVariable("id") UUID riderId,
            @Valid @RequestBody RiderLocationRequest request
    ) {
        AuthenticatedActor actor = currentActor.requireActor();
        if (actor.role() != ActorRole.RIDER || !actor.id().equals(riderId)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "RIDER_ACCESS_DENIED",
                    "Only the rider can update their own location"
            );
        }

        GeoValidation.requireValidRedisGeoCoordinates(request.lat(), request.lng());
        RiderLocationSnapshot saved = riderLocationService.recordLocation(riderId, request.lat(), request.lng());
        return new RiderLocationResponse(
                saved.riderId().toString(),
                saved.lat(),
                saved.lng(),
                saved.online(),
                saved.updatedAt()
        );
    }
}
