package com.tomato.live.payment.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(name = "PaymentWebhookResponse", description = "Acknowledgement of a verified payment. Order lifecycle status remains PLACED.")
public record PaymentWebhookResponse(
        boolean received,
        String order_id,
        String payment_status
) {
}
