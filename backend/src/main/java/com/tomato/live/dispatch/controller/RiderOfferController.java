package com.tomato.live.dispatch.controller;

import com.tomato.live.auth.security.CurrentActor;
import com.tomato.live.common.error.ApiErrorResponse;
import com.tomato.live.dispatch.dto.RiderOffersResponse;
import com.tomato.live.dispatch.service.OfferService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/riders")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Riders", description = "Rider location pings, active offers, and offer acceptance")
public class RiderOfferController {

    private final CurrentActor currentActor;
    private final OfferService offerService;

    public RiderOfferController(CurrentActor currentActor, OfferService offerService) {
        this.currentActor = currentActor;
        this.offerService = offerService;
    }

    @GetMapping("/{id}/offers")
    @Operation(
            summary = "List rider's active unexpired offers",
            description = "Returns only live, unexpired PENDING offers for READY unassigned orders belonging to the authenticated rider. Returns {\"offers\":[]} when none exist."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Active offers envelope",
                    content = @Content(mediaType = "application/json",
                            examples = @ExampleObject(value = "{\"offers\":[{\"offer_id\":\"11111111-1111-4111-8111-111111111111\",\"order_id\":\"22222222-2222-4222-8222-222222222222\"}]}"))),
            @ApiResponse(responseCode = "401", description = "Authentication required",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Only the matching rider can access these offers",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public RiderOffersResponse getOffers(@PathVariable("id") UUID riderId) {
        return offerService.getActiveOffers(currentActor.requireActor(), riderId);
    }
}
