package com.tomato.live.order.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

@Schema(
        name = "CreateOrderRequest",
        description = "Minimal mock order request. Customer is derived from the bearer JWT and pickup coordinates from the restaurant profile. Note: real commerce deployments must price orders from a trusted server-side catalog."
)
public record CreateOrderRequest(
        @NotBlank(message = "restaurant_id is required")
        @Schema(description = "Target restaurant UUID string", example = "11111111-1111-4111-8111-111111111111")
        String restaurant_id,

        @NotNull(message = "total is required")
        @DecimalMin(value = "0.01", message = "total must be positive")
        @Schema(description = "Positive exact monetary amount (max 2 decimal places)", example = "250.00")
        BigDecimal total,

        @Valid
        @Schema(description = "Optional delivery coordinates; defaults to the authenticated customer's persisted location if omitted")
        LocationDto delivery_location
) {
}
