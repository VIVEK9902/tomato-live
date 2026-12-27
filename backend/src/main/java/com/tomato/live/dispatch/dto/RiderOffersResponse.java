package com.tomato.live.dispatch.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(name = "RiderOffersResponse", description = "Active unexpired pending offers for the authenticated rider.")
public record RiderOffersResponse(
        List<OfferItem> offers
) {
    @Schema(name = "RiderOfferItem")
    public record OfferItem(
            @Schema(description = "Offer UUID string") String offer_id,
            @Schema(description = "Order UUID string") String order_id
    ) {
    }
}
