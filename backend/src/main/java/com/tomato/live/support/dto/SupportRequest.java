package com.tomato.live.support.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(name = "SupportRequest", description = "Customer question about one of their own orders.")
public record SupportRequest(
        @NotBlank(message = "order_id is required")
        @Schema(description = "UUID of the authenticated customer's order", example = "11111111-1111-4111-8111-111111111111")
        String order_id,

        @NotBlank(message = "question is required")
        @Size(max = 500, message = "question must be at most 500 characters")
        @Schema(description = "Natural-language question about order status, ETA, or delay", example = "Where is my order?")
        String question
) {
}
