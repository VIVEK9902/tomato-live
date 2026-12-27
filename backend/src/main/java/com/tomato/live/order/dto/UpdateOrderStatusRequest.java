package com.tomato.live.order.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(name = "UpdateOrderStatusRequest", description = "Requested order lifecycle transition.")
public record UpdateOrderStatusRequest(
        @NotBlank(message = "status is required")
        @Schema(
                description = "Target order lifecycle status",
                allowableValues = {"ACCEPTED", "READY", "PICKED_UP", "DELIVERED", "CANCELLED"},
                example = "ACCEPTED"
        )
        String status,

        @Size(max = 255, message = "reason must be at most 255 characters")
        @Schema(description = "Optional reason (primarily for CANCELLED transitions)", example = "Customer requested cancellation")
        String reason
) {
}
