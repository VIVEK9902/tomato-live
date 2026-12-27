package com.tomato.live.support.controller;

import com.tomato.live.auth.security.CurrentActor;
import com.tomato.live.common.error.ApiErrorResponse;
import com.tomato.live.common.web.RequestIdFilter;
import com.tomato.live.support.dto.SupportRequest;
import com.tomato.live.support.dto.SupportResponse;
import com.tomato.live.support.service.SupportService;
import com.tomato.live.support.service.SupportService.RateLimitedException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/support")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Support", description = "Grounded AI customer support using native Groq function calling with deterministic fallback")
public class SupportController {

    private final CurrentActor currentActor;
    private final SupportService supportService;

    public SupportController(CurrentActor currentActor, SupportService supportService) {
        this.currentActor = currentActor;
        this.supportService = supportService;
    }

    @PostMapping(value = "/ask", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(
            summary = "Ask a grounded question about your order",
            description = "CUSTOMER-only endpoint. Authorizes order ownership BEFORE invoking Groq (openai/gpt-oss-20b) with read-only server-bound tools (`get_order_status`, `get_delivery_eta`, `classify_delay`). Falls back deterministically (`mode=FALLBACK`) if AI is disabled, rate-limited, timed out, misbehaving, or out of quota. Never invents statuses or ETAs."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Grounded support answer (mode=AI or FALLBACK)",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = SupportResponse.class),
                            examples = {
                                    @ExampleObject(name = "AI Mode", value = "{\"order_id\":\"11111111-1111-4111-8111-111111111111\",\"question\":\"Where is my order?\",\"answer\":\"Your order has been picked up and is on its way. Estimated arrival is approximately 9 minutes.\",\"status\":\"PICKED_UP\",\"eta_seconds\":540,\"eta_available\":true,\"eta_unavailable_reason\":null,\"delay_reason\":\"ON_TIME\",\"is_delayed\":false,\"mode\":\"AI\",\"tools_used\":[\"get_delivery_eta\"],\"answered_at\":\"2026-12-27T10:00:00Z\"}"),
                                    @ExampleObject(name = "Fallback Mode", value = "{\"order_id\":\"11111111-1111-4111-8111-111111111111\",\"question\":\"Why is my order late?\",\"answer\":\"Your food is ready, but earlier delivery offers expired before a rider accepted. We are searching for another nearby rider.\",\"status\":\"READY\",\"eta_seconds\":null,\"eta_available\":false,\"eta_unavailable_reason\":\"AWAITING_RIDER\",\"delay_reason\":\"OFFER_TIMEOUT\",\"is_delayed\":true,\"mode\":\"FALLBACK\",\"tools_used\":[\"classify_delay\"],\"answered_at\":\"2026-12-27T10:00:00Z\"}")
                            })),
            @ApiResponse(responseCode = "400", description = "Validation or malformed JSON error",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Authentication required",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Only CUSTOMER actors may use this endpoint",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Order not found or owned by another customer",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "429", description = "Per-customer support rate limit exceeded (includes Retry-After header)",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public ResponseEntity<?> ask(@Valid @RequestBody SupportRequest request, HttpServletRequest servletRequest) {
        try {
            return ResponseEntity.ok(supportService.ask(currentActor.requireActor(), request).response());
        } catch (RateLimitedException ex) {
            String requestId = RequestIdFilter.resolveRequestId(servletRequest);
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header("Retry-After", Long.toString(ex.retryAfterSeconds()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(ApiErrorResponse.of("RATE_LIMITED", "Too many support requests; please retry shortly", requestId));
        }
    }
}
