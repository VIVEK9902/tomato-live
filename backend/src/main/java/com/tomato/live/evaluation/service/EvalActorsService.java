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
import com.tomato.live.rider.store.RiderLocationStore;
import com.tomato.live.rider.store.RiderLocationStore.RiderSeedLocation;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

@Service
@EnableConfigurationProperties(EvalProperties.class)
public class EvalActorsService {

    private static final double GOLDEN_ANGLE_RAD = Math.PI * (3.0 - Math.sqrt(5.0));
    private static final double RIDER_SEED_MAX_OFFSET_DEG = 0.012; // ~1.3 km around requested center

    private final EvalProperties evalProperties;
    private final ActorProvisioningService actorProvisioningService;
    private final JwtTokenService jwtTokenService;
    private final RiderLocationStore riderLocationStore;

    public EvalActorsService(
            EvalProperties evalProperties,
            ActorProvisioningService actorProvisioningService,
            JwtTokenService jwtTokenService,
            RiderLocationStore riderLocationStore
    ) {
        this.evalProperties = evalProperties;
        this.actorProvisioningService = actorProvisioningService;
        this.jwtTokenService = jwtTokenService;
        this.riderLocationStore = riderLocationStore;
    }

    public EvalActorsResponse provision(EvalActorsRequest request) {
        if (!evalProperties.enabled()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Evaluation provisioning is disabled");
        }

        validateLimitsAndCoordinates(request);

        // Commits PostgreSQL actors/profiles first; Redis seeding runs strictly AFTER commit
        // so locations never point to uncommitted/missing actor records.
        ProvisionedBatch batch = actorProvisioningService.provisionEvaluationBatch(
                request.riders(),
                request.restaurants(),
                request.customers(),
                request.near().lat(),
                request.near().lng(),
                request.rider_capacity()
        );

        seedInitialRiderLocations(batch.riders(), request.near().lat(), request.near().lng());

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

    private void seedInitialRiderLocations(List<ProvisionedActor> riders, double centerLat, double centerLng) {
        if (riders.isEmpty()) {
            return;
        }
        double baseAngle = ThreadLocalRandom.current().nextDouble(0.0, 2.0 * Math.PI);
        double cosLat = Math.max(0.2, Math.cos(Math.toRadians(centerLat)));
        List<RiderSeedLocation> seedLocations = new ArrayList<>(riders.size());

        for (int i = 0; i < riders.size(); i++) {
            double radiusFraction = Math.sqrt((i + 0.5) / riders.size());
            double radius = RIDER_SEED_MAX_OFFSET_DEG * radiusFraction;
            double angle = baseAngle + (i * GOLDEN_ANGLE_RAD);
            double lat = GeoValidation.clampRedisGeoLatitude(centerLat + radius * Math.sin(angle));
            double lng = GeoValidation.normalizeLongitude(centerLng + (radius * Math.cos(angle)) / cosLat);
            seedLocations.add(new RiderSeedLocation(
                    riders.get(i).id(),
                    GeoValidation.toCoordinate(lat).doubleValue(),
                    GeoValidation.toCoordinate(lng).doubleValue()
            ));
        }

        riderLocationStore.seedLocations(seedLocations);
    }

    private void validateLimitsAndCoordinates(EvalActorsRequest request) {
        GeoValidation.requireValidRedisGeoCoordinates(request.near().lat(), request.near().lng());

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
