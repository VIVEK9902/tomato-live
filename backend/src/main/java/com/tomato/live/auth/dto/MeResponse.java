package com.tomato.live.auth.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(name = "MeResponse", description = "Authenticated actor details derived from the verified JWT.")
public record MeResponse(
        @Schema(description = "Actor UUID as a string", example = "9c3d4f8a-4e27-4a9c-96f3-4d9f1b4c2d10")
        String id,
        @Schema(description = "Actor role", allowableValues = {"CUSTOMER", "RESTAURANT", "RIDER", "ADMIN"}, example = "CUSTOMER")
        String role,
        @Schema(description = "Synthetic or operator display name", example = "Customer-9c3d4f8a")
        String display_name,
        @Schema(description = "Concurrent active order capacity (present only for RIDER actors)", example = "2")
        Integer capacity
) {
}
