package com.tomato.live.evaluation.controller;

import com.tomato.live.common.error.ApiErrorResponse;
import com.tomato.live.evaluation.dto.EvalActorsRequest;
import com.tomato.live.evaluation.dto.EvalActorsResponse;
import com.tomato.live.evaluation.service.EvalActorsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/eval")
@Tag(name = "Evaluation", description = "Flag-gated synthetic actor provisioning (EVAL_ENABLED=true)")
public class EvalActorsController {

    private final EvalActorsService evalActorsService;

    public EvalActorsController(EvalActorsService evalActorsService) {
        this.evalActorsService = evalActorsService;
    }

    @PostMapping("/actors")
    @Operation(
            summary = "Provision evaluation actors",
            description = "Creates disposable synthetic riders, restaurants, and customers near the provided coordinates and returns scoped HS256 bearer JWTs. Enabled only when EVAL_ENABLED=true (returns 404 when disabled). Never provisions ADMIN actors. Note: initial rider Redis GEO presence seeding is added in Phase 06."
    )
    @SecurityRequirements
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Actors provisioned successfully"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Validation failure or malformed JSON",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiErrorResponse.class),
                            examples = @ExampleObject(value = "{\"error\":{\"code\":\"VALIDATION_FAILED\",\"message\":\"Rider capacity must be positive\",\"request_id\":\"req-123\"}}")
                    )
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Evaluation provisioning is disabled (EVAL_ENABLED=false)",
                    content = @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiErrorResponse.class),
                            examples = @ExampleObject(value = "{\"error\":{\"code\":\"NOT_FOUND\",\"message\":\"Evaluation provisioning is disabled\",\"request_id\":\"req-123\"}}")
                    )
            )
    })
    public EvalActorsResponse provisionActors(
            @RequestBody(
                    required = true,
                    description = "Counts, center coordinate, and rider capacity",
                    content = @Content(
                            mediaType = "application/json",
                            examples = @ExampleObject(
                                    name = "Small smoke batch",
                                    value = "{\"riders\":2,\"restaurants\":1,\"customers\":1,\"near\":{\"lat\":16.5062,\"lng\":80.6480},\"rider_capacity\":2}"
                            )
                    )
            )
            @Valid @org.springframework.web.bind.annotation.RequestBody EvalActorsRequest request
    ) {
        return evalActorsService.provision(request);
    }
}
