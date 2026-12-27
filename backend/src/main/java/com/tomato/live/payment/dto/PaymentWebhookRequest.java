package com.tomato.live.payment.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;

@Schema(name = "PaymentWebhookRequest", description = "Mock provider payment event payload (must match exact signed bytes).")
public record PaymentWebhookRequest(
        @Schema(description = "Globally unique provider event ID", example = "evt_unique_123")
        String id,
        @Schema(description = "Event type (supported: payment.succeeded)", example = "payment.succeeded")
        String type,
        @Schema(description = "Payment event data")
        PaymentData data
) {
    @Schema(name = "PaymentWebhookData")
    public record PaymentData(
            @Schema(description = "Target order UUID string", example = "33333333-3333-4333-8333-333333333333")
            String order_id,
            @Schema(description = "Exact payment amount matching the order total", example = "250.00")
            BigDecimal amount
    ) {
    }
}
