package com.tomato.live.rider.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

@Schema(name = "RiderLocationRequest", description = "Rider current WGS84 coordinates (Redis GEO bounds).")
public record RiderLocationRequest(
        @NotNull(message = "lat is required")
        @DecimalMin(value = "-85.05112878", message = "Latitude must be between -85.05112878 and 85.05112878")
        @DecimalMax(value = "85.05112878", message = "Latitude must be between -85.05112878 and 85.05112878")
        @Schema(description = "Latitude (decimal degrees, Web Mercator bounds)", example = "16.5062")
        Double lat,

        @NotNull(message = "lng is required")
        @DecimalMin(value = "-180.0", message = "Longitude must be between -180 and 180")
        @DecimalMax(value = "180.0", message = "Longitude must be between -180 and 180")
        @Schema(description = "Longitude (decimal degrees)", example = "80.6480")
        Double lng
) {
}
