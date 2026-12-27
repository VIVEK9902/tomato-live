package com.tomato.live.dispatch.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(name = "AcceptOfferResponse", description = "Confirmed offer acceptance. Order remains READY until explicit pickup.")
public record AcceptOfferResponse(
        String offer_id,
        String order_id,
        String rider_id,
        String status,
        String order_status
) {
}
