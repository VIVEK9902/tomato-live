package com.tomato.live.evaluation.service;

import com.tomato.live.actor.service.ActorProvisioningService;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedActor;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedBatch;
import com.tomato.live.auth.service.JwtTokenService;
import com.tomato.live.common.error.ApiException;
import com.tomato.live.common.validation.GeoValidation;
import com.tomato.live.evaluation.config.EvalProperties;
import com.tomato.live.evaluation.dto.EvalActorsRequest;
import com.tomato.live.evaluation.dto.EvalActorsResponse;
import com.tomato.live.evaluation.dto.EvalActorsResponse.RiderActorResponse;
import com.tomato.live.evaluation.dto.EvalActorsResponse.SimpleActorResponse;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@EnableConfigurationProperties(EvalProperties.class)
public class EvalActorsService {

    private final EvalProperties evalProperties;
    private final ActorProvisioningService actorProvisioningService;
    private final JwtTokenService jwtTokenService;

    public EvalActorsService(
            EvalProperties evalProperties,
            ActorProvisioningService actorProvisioningService,
            JwtTokenService jwtTokenService
    ) {
        this.evalProperties = evalProperties;
        this.actorProvisioningService = actorProvisioningService;
        this.jwtTokenService = jwtTokenService;
    }

    public EvalActorsResponse provision(EvalActorsRequest request) {
        if (!evalProperties.enabled()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Evaluation provisioning is disabled");
        }

        validateLimitsAndCoordinates(request);

        ProvisionedBatch batch = actorProvisioningService.provisionEvaluationBatch(
                request.riders(),
                request.restaurants(),
                request.customers(),
                request.near().lat(),
                request.near().lng(),
                request.rider_capacity()
        );

        List<RiderActorResponse> riders = batch.riders().stream()
                .map(this::toRiderResponse)
                .toList();
        List<SimpleActorResponse> restaurants = batch.restaurants().stream()
                .map(this::toSimpleResponse)
                .toList();
        List<SimpleActorResponse> customers = batch.customers().stream()
                .map(this::toSimpleResponse)
                .toList();

        return new EvalActorsResponse(riders, restaurants, customers);
    }

    private void validateLimitsAndCoordinates(EvalActorsRequest request) {
        GeoValidation.requireValidCoordinates(request.near().lat(), request.near().lng());

        if (request.riders() > evalProperties.maxRiders()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "riders count exceeds limit of " + evalProperties.maxRiders()
            );
        }
        if (request.restaurants() > evalProperties.maxRestaurants()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "restaurants count exceeds limit of " + evalProperties.maxRestaurants()
            );
        }
        if (request.customers() > evalProperties.maxCustomers()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "customers count exceeds limit of " + evalProperties.maxCustomers()
            );
        }
        long total = (long) request.riders() + request.restaurants() + request.customers();
        if (total > evalProperties.maxTotalActors()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "Total requested actors exceeds limit of " + evalProperties.maxTotalActors()
            );
        }
        if (request.rider_capacity() > evalProperties.maxRiderCapacity()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "rider_capacity exceeds limit of " + evalProperties.maxRiderCapacity()
            );
        }
    }

    private RiderActorResponse toRiderResponse(ProvisionedActor actor) {
        String token = jwtTokenService.issueToken(actor.id(), actor.role());
        return new RiderActorResponse(actor.id().toString(), token, actor.capacity());
    }

    private SimpleActorResponse toSimpleResponse(ProvisionedActor actor) {
        String token = jwtTokenService.issueToken(actor.id(), actor.role());
        return new SimpleActorResponse(actor.id().toString(), token);
    }
}
