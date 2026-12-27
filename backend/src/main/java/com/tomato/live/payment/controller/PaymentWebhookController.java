package com.tomato.live.payment.controller;

import com.tomato.live.common.error.ApiErrorResponse;
import com.tomato.live.payment.dto.PaymentWebhookResponse;
import com.tomato.live.payment.service.PaymentWebhookService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
@Tag(name = "Payments", description = "HMAC-SHA256 verified payment webhooks (no bearer JWT required)")
public class PaymentWebhookController {

    private final PaymentWebhookService paymentWebhookService;

    public PaymentWebhookController(PaymentWebhookService paymentWebhookService) {
        this.paymentWebhookService = paymentWebhookService;
    }

    @PostMapping(value = "/webhook", consumes = MediaType.ALL_VALUE)
    @SecurityRequirements
    @Operation(
            summary = "Process signed payment webhook",
            description = "Authenticates via raw-body X-Signature: t=<unix>,v1=<hex HMAC-SHA256(secret, '<t>.<raw body>')> with a configurable 300s timestamp tolerance. No JWT is required. Records payment.succeeded idempotently (setting orders.paid_at while keeping status=PLACED). Replayed event IDs return 409 PAYMENT_REPLAY; different event IDs on an already-paid order return 409 ALREADY_PAID."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Payment recorded; order status remains PLACED"),
            @ApiResponse(responseCode = "400", description = "Malformed JSON or invalid event payload",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Missing, malformed, stale, or invalid HMAC signature",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class),
                            examples = @ExampleObject(value = "{\"error\":{\"code\":\"INVALID_SIGNATURE\",\"message\":\"Invalid webhook signature\",\"request_id\":\"req-123\"}}"))),
            @ApiResponse(responseCode = "404", description = "Order not found",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "PAYMENT_REPLAY, ALREADY_PAID, ORDER_CANCELLED, or AMOUNT_MISMATCH",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class),
                            examples = @ExampleObject(value = "{\"error\":{\"code\":\"PAYMENT_REPLAY\",\"message\":\"Payment event already processed\",\"request_id\":\"req-123\"}}")))
    })
    public PaymentWebhookResponse handleWebhook(
            @Parameter(name = "X-Signature", required = true, description = "t=<unix seconds>,v1=<64-char hex HMAC-SHA256(PAYMENT_WEBHOOK_SECRET, '<t>.<raw body>')>")
            @RequestHeader(value = "X-Signature", required = false) String signatureHeader,
            @RequestBody(
                    required = true,
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(value = "{\"id\":\"evt_unique_123\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"33333333-3333-4333-8333-333333333333\",\"amount\":250.00}}")
                    )
            )
            @org.springframework.web.bind.annotation.RequestBody(required = false) byte[] rawBody
    ) {
        return paymentWebhookService.processWebhook(signatureHeader, rawBody);
    }
}
