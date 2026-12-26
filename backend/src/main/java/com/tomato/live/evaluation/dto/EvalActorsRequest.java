package com.tomato.live.evaluation.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

@Schema(
        name = "EvalActorsRequest",
        description = "Synthetic evaluation actor batch request. Never issues ADMIN actors."
)
public record EvalActorsRequest(
        @NotNull(message = "riders count is required")
        @Min(value = 0, message = "riders count must be non-negative")
        @Schema(description = "Number of rider actors to create", example = "2", minimum = "0")
        Integer riders,

        @NotNull(message = "restaurants count is required")
        @Min(value = 0, message = "restaurants count must be non-negative")
        @Schema(description = "Number of restaurant actors to create", example = "1", minimum = "0")
        Integer restaurants,

        @NotNull(message = "customers count is required")
        @Min(value = 0, message = "customers count must be non-negative")
        @Schema(description = "Number of customer actors to create", example = "1", minimum = "0")
        Integer customers,

        @NotNull(message = "near location is required")
        @Valid
        @Schema(description = "Center coordinate for generated nearby restaurant and customer fixtures")
        NearLocation near,

        @NotNull(message = "rider_capacity is required")
        @Min(value = 1, message = "Rider capacity must be positive")
        @Schema(description = "Maximum concurrent active orders per created rider", example = "2", minimum = "1")
        Integer rider_capacity
) {
    @Schema(name = "NearLocation", description = "Geographic center coordinate (WGS84)")
    public record NearLocation(
            @NotNull(message = "near.lat is required")
            @DecimalMin(value = "-90.0", message = "Latitude must be between -90 and 90")
            @DecimalMax(value = "90.0", message = "Latitude must be between -90 and 90")
            @Schema(description = "Latitude in decimal degrees", example = "16.5062")
            Double lat,

            @NotNull(message = "near.lng is required")
            @DecimalMin(value = "-180.0", message = "Longitude must be between -180 and 180")
            @DecimalMax(value = "180.0", message = "Longitude must be between -180 and 180")
            @Schema(description = "Longitude in decimal degrees", example = "80.6480")
            Double lng
    ) {
    }
}
