package com.tomato.live.evaluation.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(
        name = "EvalActorsResponse",
        description = "Provisioned synthetic actors and scoped bearer JWTs (no outer wrapper)."
)
public record EvalActorsResponse(
        @Schema(description = "Provisioned rider actors")
        List<RiderActorResponse> riders,
        @Schema(description = "Provisioned restaurant actors")
        List<SimpleActorResponse> restaurants,
        @Schema(description = "Provisioned customer actors")
        List<SimpleActorResponse> customers
) {
    @Schema(name = "EvalRiderActor")
    public record RiderActorResponse(
            @Schema(description = "Rider actor UUID string", example = "11111111-1111-4111-8111-111111111111")
            String id,
            @Schema(description = "Scoped HS256 bearer JWT for this rider")
            String token,
            @Schema(description = "Configured concurrent capacity", example = "2")
            int capacity
    ) {
    }

    @Schema(name = "EvalSimpleActor")
    public record SimpleActorResponse(
            @Schema(description = "Actor UUID string", example = "22222222-2222-4222-8222-222222222222")
            String id,
            @Schema(description = "Scoped HS256 bearer JWT for this actor")
            String token
    ) {
    }
}
